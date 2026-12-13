package com.mohammed.audiostudio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import com.mohammed.audiostudio.dsp.Dsp;

/** Whole-recording waveform where the user marks one part (for example the noise sample). */
public final class WavePicker extends View {
    public interface Listener { void onPicked(long a, long b); }

    private float[] buckets = new float[0];
    private long total = 1;
    private long a = -1, b = -1;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private Listener listener;
    private int dragging; // 0 none, 1 start edge, 2 end edge, 3 new range
    private long anchor;
    private String message = "جاري تحميل الموجة…";

    public WavePicker(Context c) {
        super(c);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
    }

    public void setListener(Listener l) { listener = l; }

    /** Peaks per bucket over [0, total) samples of the recording. */
    public void setData(float[] peaks, long totalSamples) {
        buckets = peaks;
        total = Math.max(1, totalSamples);
        message = null;
        invalidate();
    }

    public void setRange(long from, long to) {
        a = from; b = to;
        invalidate();
    }

    public long start() { return a; }

    public long end() { return b; }

    private float xOf(long s) { return getPaddingLeft() + (float) s / total * (getWidth() - getPaddingLeft() - getPaddingRight()); }

    private long sampleAt(float x) {
        float w = getWidth() - getPaddingLeft() - getPaddingRight();
        return Math.max(0, Math.min(total, Math.round((x - getPaddingLeft()) / Math.max(1, w) * total)));
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        r.set(0, 0, w, h);
        p.setColor(Theme.SURFACE2);
        c.drawRoundRect(r, Theme.dpf(getContext(), 12), Theme.dpf(getContext(), 12), p);
        if (message != null) {
            p.setColor(Theme.TEXT2);
            p.setTextSize(Theme.dpf(getContext(), 13));
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(message, w / 2, h / 2, p);
            return;
        }
        float mid = h / 2f, half = h / 2f - Theme.dpf(getContext(), 8);
        int n = buckets.length;
        float bw = (w - getPaddingLeft() - getPaddingRight()) / Math.max(1, n);
        for (int i = 0; i < n; i++) {
            float x = getPaddingLeft() + i * bw;
            long s = (long) ((double) i / n * total);
            boolean in = a >= 0 && s >= a && s < b;
            p.setColor(in ? Theme.AMBER : Theme.alpha(Theme.ACCENT2, 0.75f));
            float v = level(buckets[i]) * half;
            c.drawRect(x, mid - v, x + Math.max(1f, bw - 0.5f), mid + v + 1, p);
        }
        if (a >= 0 && b > a) {
            float x1 = xOf(a), x2 = xOf(b);
            p.setColor(Theme.alpha(Theme.AMBER, 0.18f));
            c.drawRect(x1, 0, x2, h, p);
            p.setColor(Theme.AMBER);
            float hw = Theme.dpf(getContext(), 3);
            c.drawRect(x1 - hw / 2, 0, x1 + hw / 2, h, p);
            c.drawRect(x2 - hw / 2, 0, x2 + hw / 2, h, p);
            float kr = Theme.dpf(getContext(), 9);
            c.drawCircle(x1, h - kr, kr, p);
            c.drawCircle(x2, h - kr, kr, p);
        }
    }

    private static float level(float peak) {
        if (peak <= 1e-5f) return 0f;
        return (float) Math.max(0, Math.min(1, 1 + Dsp.gainToDb(peak) / 50f));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (message != null) return false;
        float x = e.getX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                getParent().requestDisallowInterceptTouchEvent(true);
                float grab = Theme.dpf(getContext(), 24);
                if (a >= 0 && Math.abs(x - xOf(a)) < grab) dragging = 1;
                else if (a >= 0 && Math.abs(x - xOf(b)) < grab) dragging = 2;
                else { dragging = 3; anchor = sampleAt(x); }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                long s = sampleAt(x);
                if (dragging == 1) a = Math.min(s, b - 1);
                else if (dragging == 2) b = Math.max(s, a + 1);
                else if (dragging == 3) { a = Math.min(anchor, s); b = Math.max(anchor, s); }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = 0;
                if (listener != null && a >= 0 && b > a) listener.onPicked(a, b);
                return true;
            default:
                return true;
        }
    }
}
