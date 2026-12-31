package com.example.irlcam;

import android.content.Context;
import android.graphics.*;
import android.media.*;
import android.view.View;

/** Thanh mức âm mic. Khi chưa live, tự đọc mic để thử trước. */
public class MeterView extends View {
    private final Paint paint = new Paint();
    private volatile float level;
    private volatile boolean running;
    private Thread thread;

    public MeterView(Context c) { super(c); }

    public void feed(byte[] pcm, int size) {
        int peak = 0;
        for (int i = 0; i + 1 < size; i += 2) peak = Math.max(peak, Math.abs((short) ((pcm[i] & 255) | pcm[i + 1] << 8)));
        float now = (float) Math.max(0, 1 + 20 * Math.log10(peak / 32767.0 + 1e-6) / 50);
        level = Math.max(now, level * 0.8f);
        postInvalidate();
    }

    public void listen() {
        if (thread != null) return;
        running = true;
        thread = new Thread(() -> {
            try {
                AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.MIC, 48000,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 16384);
                r.startRecording();
                byte[] b = new byte[4096];
                while (running) { int n = r.read(b, 0, b.length); if (n <= 0) break; feed(b, n); }
                r.release();
            } catch (Exception ignored) { }
        });
        thread.start();
    }

    public void release() {
        running = false;
        if (thread != null) try { thread.join(500); } catch (InterruptedException ignored) { }
        thread = null;
        level = 0;
        postInvalidate();
    }

    @Override protected void onDraw(Canvas c) {
        float step = getWidth() / 18f;
        for (int i = 0; i < 18; i++) {
            paint.setColor(i >= level * 18 ? 0x66000000 : i < 12 ? 0xFF3DDC84 : i < 15 ? 0xFFFFC107 : 0xFFFF5252);
            c.drawRect(i * step, 0, (i + 0.7f) * step, getHeight(), paint);
        }
    }
}
