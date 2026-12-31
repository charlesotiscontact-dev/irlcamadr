package com.example.irlcam;

import android.content.Context;
import android.graphics.Rect;
import com.pedro.encoder.input.video.facedetector.Face;
import android.opengl.GLES20;
import android.opengl.Matrix;
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender;
import com.pedro.encoder.utils.gl.GlUtil;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Làm mờ hoặc pixel vùng khuôn mặt, hoặc mọi thứ ngoài khuôn mặt. */
public class FaceFilter extends BaseFilterRender {
    private static final String VERTEX = "attribute vec4 aPosition; attribute vec4 aTextureCoord;"
        + "uniform mat4 uMVPMatrix; uniform mat4 uSTMatrix; varying vec2 vUv;"
        + "void main(){ gl_Position=uMVPMatrix*aPosition; vUv=(uSTMatrix*aTextureCoord).xy; }";
    private static final String FRAGMENT = "precision mediump float; uniform sampler2D uSampler;"
        + "uniform vec4 uFaces[3]; uniform float uPixel; uniform float uInvert; varying vec2 vUv;"
        + "void main(){ float m=0.0; for(int i=0;i<3;i++){ vec4 f=uFaces[i];"
        + "  if(f.z>0.0) m=max(m,1.0-smoothstep(0.85,1.1,length((vUv-f.xy)/f.zw))); }"
        + " m=mix(m,1.0-m,uInvert); vec4 c=texture2D(uSampler,vUv); vec4 e=c;"
        + " if(m>0.0){ if(uPixel>0.5){ vec2 g=vec2(48.0,27.0); e=texture2D(uSampler,(floor(vUv*g)+0.5)/g); }"
        + "  else { e=vec4(0.0); for(int x=0;x<4;x++) for(int y=0;y<4;y++)"
        + "   e+=texture2D(uSampler,vUv+(vec2(float(x),float(y))-1.5)*vec2(0.009,0.016)); e/=16.0; } }"
        + " gl_FragColor=mix(c,e,m); }";

    private int program, aPosition, aTexture;
    private volatile float[] faces = new float[12];
    private volatile float pixel, invert;
    private long seen;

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

    public void update(Face[] found, Rect sensor) {
        long now = System.currentTimeMillis();
        if (found.length == 0 && now - seen < 1000) return; // giữ vị trí cũ để mặt không lộ khi mất dấu
        if (found.length > 0) seen = now;
        float w = sensor.width(), h = w * 9 / 16, top = (sensor.height() - h) / 2;
        float[] out = new float[12];
        for (int i = 0; i < Math.min(3, found.length); i++) {
            Rect r = found[i].getRect();
            out[i * 4] = r.exactCenterX() / w;
            out[i * 4 + 1] = 1 - (r.exactCenterY() - top) / h;
            out[i * 4 + 2] = r.width() * 0.7f / w;
            out[i * 4 + 3] = r.height() * 0.85f / h;
        }
        faces = out;
    }

    @Override protected void initGlFilter(Context context) {
        program = GlUtil.createProgram(VERTEX, FRAGMENT);
        aPosition = GLES20.glGetAttribLocation(program, "aPosition");
        aTexture = GLES20.glGetAttribLocation(program, "aTextureCoord");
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
        GLES20.glUniformMatrix4fv(uniform("uMVPMatrix"), 1, false, MVPMatrix, 0);
        GLES20.glUniformMatrix4fv(uniform("uSTMatrix"), 1, false, STMatrix, 0);
        GLES20.glUniform4fv(uniform("uFaces"), 3, faces, 0);
        GLES20.glUniform1f(uniform("uPixel"), pixel);
        GLES20.glUniform1f(uniform("uInvert"), invert);
        GLES20.glUniform1i(uniform("uSampler"), 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, previousTexId);
    }

    @Override protected void disableResources() { GlUtil.disableResources(aTexture, aPosition); }
    @Override public void release() { GLES20.glDeleteProgram(program); }
}
