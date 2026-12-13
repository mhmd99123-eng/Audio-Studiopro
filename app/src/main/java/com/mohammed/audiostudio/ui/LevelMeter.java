package com.mohammed.audiostudio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import com.mohammed.audiostudio.dsp.Dsp;

/** Horizontal input level meter (dBFS, -60..0). */
public final class LevelMeter extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private float level, hold;
    private long holdTime;

    public LevelMeter(Context c) { super(c); setLayoutDirection(LAYOUT_DIRECTION_LTR); }

    public void set(float peak) {
        float v = norm(peak);
        level = Math.max(v, level * 0.85f);
        long now = System.currentTimeMillis();
        if (v >= hold || now - holdTime > 1200) { hold = v; holdTime = now; }
        invalidate();
    }

    public void reset() { level = hold = 0; invalidate(); }

    private static float norm(float peak) {
        if (peak <= 1e-6f) return 0f;
        return Math.max(0f, Math.min(1f, 1f + Dsp.gainToDb(peak) / 60f));
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), rad = h / 2f;
        r.set(0, 0, w, h);
        p.setColor(Theme.SURFACE2);
        c.drawRoundRect(r, rad, rad, p);
        int color = level > 0.95f ? Theme.RED : level > 0.8f ? Theme.AMBER : Theme.GREEN;
        p.setColor(color);
        r.set(0, 0, Math.max(h, w * level), h);
        if (level > 0) c.drawRoundRect(r, rad, rad, p);
        p.setColor(Theme.TEXT);
        float hx = w * hold;
        if (hold > 0) c.drawRect(hx - 2, 0, hx, h, p);
    }
}
