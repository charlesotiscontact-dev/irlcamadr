package com.example.irlcam;

import android.content.Context;
import android.graphics.*;
import android.view.View;

public class BatteryView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int level;
    private boolean charging;

    public BatteryView(Context c) { super(c); }

    public void set(int percent, boolean isCharging) { level = percent; charging = isCharging; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), r = h / 4;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x99000000);
        c.drawRoundRect(0, 0, w - 5, h, r, r, paint);
        paint.setColor(Color.WHITE);
        c.drawRect(w - 5, h * 0.3f, w, h * 0.7f, paint);
        paint.setColor(charging || level > 40 ? 0xFF2E9E57 : level > 15 ? 0xFFE09B00 : 0xFFD32F2F);
        c.drawRoundRect(3, 3, 3 + (w - 11) * level / 100f, h - 3, r, r, paint);
        paint.setColor(Color.WHITE);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setFakeBoldText(true);
        paint.setTextSize(h * 0.6f);
        c.drawText((charging ? "⚡" : "") + level + "%", (w - 5) / 2, h * 0.72f, paint);
    }
}
