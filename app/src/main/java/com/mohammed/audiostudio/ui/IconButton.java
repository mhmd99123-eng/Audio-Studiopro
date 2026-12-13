package com.mohammed.audiostudio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/** Round icon button with an optional label underneath. */
public final class IconButton extends View {
    private int icon;
    private int iconColor = Theme.TEXT;
    private int bgColor = 0;
    private String label;
    private float iconScale = 0.5f;
    private boolean pressed;
    private boolean pulse;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);

    public IconButton(Context c, int icon, String label) {
        super(c);
        this.icon = icon;
        this.label = label;
        text.setColor(Theme.TEXT2);
        text.setTextSize(Theme.dpf(c, 11));
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setClickable(true);
        setFocusable(true);
        if (label != null) setContentDescription(label);
    }

    public IconButton icon(int i) { icon = i; invalidate(); return this; }

    public IconButton color(int c) { iconColor = c; invalidate(); return this; }

    public IconButton background(int c) { bgColor = c; invalidate(); return this; }

    public IconButton scale(float s) { iconScale = s; invalidate(); return this; }

    public IconButton label(String l) { label = l; if (l != null) setContentDescription(l); invalidate(); return this; }

    public void setPulse(boolean p) {
        pulse = p;
        invalidate();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.35f);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: pressed = true; invalidate(); break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: pressed = false; invalidate(); break;
            default: break;
        }
        return super.onTouchEvent(e);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float labelH = label != null ? Theme.dpf(getContext(), 16) : 0;
        float area = Math.min(w, h - labelH);
        float cx = w / 2f, cy = (h - labelH) / 2f;
        if (bgColor != 0 || pressed) {
            paint.setStyle(Paint.Style.FILL);
            int base = bgColor != 0 ? bgColor : Theme.SURFACE2;
            if (pressed) base = Theme.alpha(base, 0.7f);
            paint.setColor(base);
            float r = area / 2f * 0.92f;
            if (pulse) {
                float t = (System.currentTimeMillis() % 1200) / 1200f;
                paint.setColor(Theme.alpha(Theme.RED, 0.35f * (1 - t)));
                c.drawCircle(cx, cy, r * (1f + 0.25f * t), paint);
                paint.setColor(base);
                postInvalidateDelayed(32);
            }
            c.drawCircle(cx, cy, r, paint);
        }
        paint.setColor(iconColor);
        Icons.draw(c, icon, cx, cy, area * iconScale, paint);
        if (label != null) {
            c.drawText(label, cx, h - Theme.dpf(getContext(), 3), text);
        }
    }
}
