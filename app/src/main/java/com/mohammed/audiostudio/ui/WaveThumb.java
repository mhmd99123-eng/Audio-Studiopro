package com.mohammed.audiostudio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Small still picture of a project's sound, as rounded bars. */
public final class WaveThumb extends View {
    public static final int BARS = 64;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float[] bars;
    private float[] lines = new float[BARS * 4];

    public WaveThumb(Context c) {
        super(c);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
    }

    public void set(float[] v) {
        bars = v;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), step = w / BARS, mid = h / 2;
        float bw = Math.min(step * 0.6f, Theme.dpf(getContext(), 2.6f));
        for (int i = 0; i < BARS; i++) {
            float v = bars == null || i >= bars.length ? 0 : bars[i];
            float half = Math.max(0.3f, v * (h / 2 - bw));
            float x = (i + 0.5f) * step;
            lines[i * 4] = x; lines[i * 4 + 1] = mid - half; lines[i * 4 + 2] = x; lines[i * 4 + 3] = mid + half;
        }
        p.setStrokeWidth(bw);
        p.setColor(bars == null ? Theme.STROKE : Theme.ACCENT);
        c.drawLines(lines, p);
    }
}
