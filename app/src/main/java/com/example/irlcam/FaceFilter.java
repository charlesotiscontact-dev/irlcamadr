package com.example.irlcam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.opengl.GLES20;
import android.opengl.Matrix;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.*;
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender;
import com.pedro.encoder.utils.gl.GlUtil;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/** AI (ML Kit) dò mặt ngay trên khung hình đang render, nên vùng che khớp mọi mức zoom và camera. */
public class FaceFilter extends BaseFilterRender {
    private static final int W = 384, H = 216;
    private static final String VERTEX = "attribute vec4 aPosition; attribute vec4 aTextureCoord;"
        + "uniform mat4 uMVPMatrix; uniform mat4 uSTMatrix; varying vec2 vUv;"
        + "void main(){ gl_Position=uMVPMatrix*aPosition; vUv=(uSTMatrix*aTextureCoord).xy; }";
    private static final String FRAGMENT = "precision mediump float; uniform sampler2D uSampler;"
        + "uniform vec4 uFaces[5]; uniform float uPixel; uniform float uInvert; uniform float uStrength; varying vec2 vUv;"
        + "vec4 cell(vec2 i,vec2 g){ vec4 s=vec4(0.0); for(int x=-1;x<=1;x++) for(int y=-1;y<=1;y++)"
        + " s+=texture2D(uSampler,(i+0.5+vec2(float(x),float(y))*0.33)/g); return s/9.0; }"
        + "void main(){ float m=0.0; for(int i=0;i<5;i++){ vec4 f=uFaces[i];"
        + "  if(f.z>0.0) m=max(m,1.0-smoothstep(0.85,1.1,length((vUv-f.xy)/f.zw))); }"
        + " m=mix(m,1.0-m,uInvert); vec4 c=texture2D(uSampler,vUv); vec4 e=c;"
        + " if(m>0.0){ float n=mix(96.0,9.0,uStrength); vec2 g=vec2(n,n*0.5625);"
        + "  if(uPixel>0.5) e=cell(floor(vUv*g),g);"
        + "  else { vec2 q=vUv*g-0.5; vec2 i=floor(q); vec2 t=smoothstep(0.0,1.0,fract(q));"
        + "   e=mix(mix(cell(i,g),cell(i+vec2(1.0,0.0),g),t.x),mix(cell(i+vec2(0.0,1.0),g),cell(i+vec2(1.0,1.0),g),t.x),t.y); } }"
        + " gl_FragColor=mix(c,e,m); }";

    private static class Track { final float[] now = new float[4], goal = new float[4]; long seen; }

    private final Map<Integer, Track> tracks = new HashMap<>();
    private final FaceDetector detector = FaceDetection.getClient(new FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.07f).enableTracking().build());
    private final ByteBuffer pixels = ByteBuffer.allocateDirect(W * H * 4);
    private final Bitmap bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
    private final float[] flip = new float[16];
    private final int[] fbo = new int[1], tex = new int[1];
    private volatile boolean busy;
    public volatile float strength = 0.6f;
    private volatile float pixel, invert;
    private boolean locked;
    private long lastScan;
    private int program, aPosition, aTexture, misses, rotation, owner = -1;

    public FaceFilter() {
        float[] v = {-1, -1, 0, 0, 0, 1, -1, 0, 1, 0, -1, 1, 0, 0, 1, 1, 1, 0, 1, 1};
        squareVertex = ByteBuffer.allocateDirect(v.length * FLOAT_SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        squareVertex.put(v).position(0);
        Matrix.setIdentityM(MVPMatrix, 0);
        Matrix.setIdentityM(STMatrix, 0);
    }

    public void setMode(boolean pixelate, boolean background) {
        pixel = pixelate ? 1 : 0;
        invert = background ? 1 : 0;
    }

    @Override protected void initGlFilter(Context context) {
        program = GlUtil.createProgram(VERTEX, FRAGMENT);
        aPosition = GLES20.glGetAttribLocation(program, "aPosition");
        aTexture = GLES20.glGetAttribLocation(program, "aTextureCoord");
        Matrix.setIdentityM(flip, 0);
        Matrix.scaleM(flip, 0, 1, -1, 1); // để ảnh đọc ra nằm đúng chiều
        int[] old = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, old, 0);
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0]);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, W, H, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glGenFramebuffers(1, fbo, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[0], 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, old[0]);
    }

    private int uniform(String name) { return GLES20.glGetUniformLocation(program, name); }

    @Override protected void drawFilter() {
        GLES20.glUseProgram(program);
        squareVertex.position(SQUARE_VERTEX_DATA_POS_OFFSET);
        GLES20.glVertexAttribPointer(aPosition, 3, GLES20.GL_FLOAT, false, SQUARE_VERTEX_DATA_STRIDE_BYTES, squareVertex);
        GLES20.glEnableVertexAttribArray(aPosition);
        squareVertex.position(SQUARE_VERTEX_DATA_UV_OFFSET);
        GLES20.glVertexAttribPointer(aTexture, 2, GLES20.GL_FLOAT, false, SQUARE_VERTEX_DATA_STRIDE_BYTES, squareVertex);
        GLES20.glEnableVertexAttribArray(aTexture);
        GLES20.glUniformMatrix4fv(uniform("uSTMatrix"), 1, false, STMatrix, 0);
        GLES20.glUniform1i(uniform("uSampler"), 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, previousTexId);
        if (!busy && System.currentTimeMillis() - lastScan > 60) { // khoảng 15 lần/giây cho đỡ nóng
            lastScan = System.currentTimeMillis();
            capture();
        }
        GLES20.glUniformMatrix4fv(uniform("uMVPMatrix"), 1, false, MVPMatrix, 0);
        GLES20.glUniform4fv(uniform("uFaces"), 5, animate(), 0);
        GLES20.glUniform1f(uniform("uPixel"), pixel);
        GLES20.glUniform1f(uniform("uStrength"), strength);
        GLES20.glUniform1f(uniform("uInvert"), invert);
    }

    /** Vẽ bản thu nhỏ của khung hình rồi đưa cho AI. */
    private void capture() {
        int[] old = new int[5];
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, old, 0);
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, old, 1);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0]);
        GLES20.glViewport(0, 0, W, H);
        GLES20.glUniformMatrix4fv(uniform("uMVPMatrix"), 1, false, flip, 0);
        GLES20.glUniform4fv(uniform("uFaces"), 5, new float[20], 0);
        GLES20.glUniform1f(uniform("uInvert"), 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        pixels.rewind();
        GLES20.glReadPixels(0, 0, W, H, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, old[0]);
        GLES20.glViewport(old[1], old[2], old[3], old[4]);
        pixels.rewind();
        bitmap.copyPixelsFromBuffer(pixels);
        busy = true;
        int turn = rotation;
        detector.process(InputImage.fromBitmap(bitmap, turn))
                .addOnSuccessListener(found -> update(found, turn))
                .addOnCompleteListener(task -> busy = false);
    }

    private synchronized void update(List<Face> found, int turn) {
        if (found.isEmpty()) { // chưa thấy mặt: thử cả ảnh xoay 180 độ
            if (++misses >= (locked ? 90 : 5)) { misses = 0; rotation = 180 - rotation; }
            return;
        }
        misses = 0;
        locked = true;
        for (Face f : found) {
            Rect r = f.getBoundingBox();
            float x = r.exactCenterX(), y = r.exactCenterY();
            if (turn == 180) { x = W - x; y = H - y; }
            Integer id = f.getTrackingId() == null ? 0 : f.getTrackingId();
            Track t = tracks.get(id);
            float[] goal = {x / W, 1 - y / H, r.width() * 0.7f / W, r.height() * 0.75f / H};
            if (t == null) {
                tracks.put(id, t = new Track());
                System.arraycopy(goal, 0, t.now, 0, 4);
            }
            System.arraycopy(goal, 0, t.goal, 0, 4);
            t.seen = System.currentTimeMillis();
        }
    }

    /** Trượt mượt vùng che theo mặt. Chế độ che nền chỉ chừa mặt lớn nhất (mặt của bạn). */
    private synchronized float[] animate() {
        long time = System.currentTimeMillis();
        tracks.values().removeIf(t -> time - t.seen > 800);
        Track mine = tracks.get(owner);
        if (mine == null || time - mine.seen > 300) {
            float best = 0;
            for (Map.Entry<Integer, Track> e : tracks.entrySet()) {
                float area = e.getValue().goal[2] * e.getValue().goal[3];
                if (area > best) { best = area; owner = e.getKey(); }
            }
        }
        float[] out = new float[20];
        int i = 0;
        for (Map.Entry<Integer, Track> e : tracks.entrySet()) {
            if (i == 5 || (invert > 0 && e.getKey() != owner)) continue;
            Track t = e.getValue();
            for (int k = 0; k < 4; k++) {
                t.now[k] += (t.goal[k] - t.now[k]) * 0.5f;
                out[i * 4 + k] = t.now[k];
            }
            i++;
        }
        return out;
    }

    @Override protected void disableResources() { GlUtil.disableResources(aTexture, aPosition); }

    @Override public void release() {
        GLES20.glDeleteProgram(program);
        GLES20.glDeleteFramebuffers(1, fbo, 0);
        GLES20.glDeleteTextures(1, tex, 0);
    }
}
