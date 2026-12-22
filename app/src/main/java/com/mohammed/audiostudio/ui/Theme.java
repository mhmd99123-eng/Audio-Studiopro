package com.mohammed.audiostudio.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

public final class Theme {
    public static final int BG = 0xFF0B0B10;
    public static final int SURFACE = 0xFF16161F;
    public static final int SURFACE2 = 0xFF21212D;
    public static final int STROKE = 0xFF31313F;
    public static final int TEXT = 0xFFF2F2F7;
    public static final int TEXT2 = 0xFFA5A5B8;
    public static final int TEXT3 = 0xFF6C6C82;
    public static final int ACCENT = 0xFF8570FF;
    public static final int ACCENT2 = 0xFFB9ADFF;
    public static final int RED = 0xFFFF4D5E;
    public static final int GREEN = 0xFF34D399;
    public static final int AMBER = 0xFFF59E0B;

    /** Voices; effects are always green and beats always amber. */
    private static final int[] VOICES = {0xFF9484FF, 0xFF6CB2FF, 0xFFF08BC0};
    private static final int EFFECTS = 0xFF4FD1A5, BEATS = 0xFFF5B14C;

    private Theme() {}

    public static int trackColor(com.mohammed.audiostudio.model.Project p, int index) {
        com.mohammed.audiostudio.model.Track t = p.tracks.get(index);
        if (t.sfx) return EFFECTS;
        if (t.loop || t.click) return BEATS;
        int n = 0;
        for (int i = 0; i < index; i++) if (!p.tracks.get(i).sfx && !p.tracks.get(i).loop && !p.tracks.get(i).click) n++;
        return VOICES[n % VOICES.length];
    }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    public static float dpf(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    public static int alpha(int color, float a) {
        return Color.argb(Math.round(Color.alpha(color) * a), Color.red(color), Color.green(color), Color.blue(color));
    }

    public static GradientDrawable rounded(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static GradientDrawable outlined(int fill, int stroke, float radiusPx, int strokePx) {
        GradientDrawable d = rounded(fill, radiusPx);
        d.setStroke(strokePx, stroke);
        return d;
    }

    /** The same background with a soft ripple when pressed. */
    public static android.graphics.drawable.Drawable pressable(android.graphics.drawable.Drawable d, float radiusPx) {
        return new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(alpha(TEXT, 0.18f)), d, rounded(Color.WHITE, radiusPx));
    }

    public static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        return t;
    }

    /** mm:ss.d for a sample position. */
    public static String time(long samples, int sr, boolean tenths) {
        if (samples < 0) samples = 0;
        long tenthsTotal = samples * 10 / sr;
        long secs = tenthsTotal / 10;
        long m = secs / 60, s = secs % 60;
        String base = (m < 10 ? "0" : "") + m + ":" + (s < 10 ? "0" : "") + s;
        return tenths ? base + "." + (tenthsTotal % 10) : base;
    }

    /** Human readable duration in Arabic, e.g. "٣ د ١٢ ث". Uses western digits for clarity. */
    public static String duration(long samples, int sr) {
        long secs = samples / sr;
        if (secs < 60) return secs + " ث";
        return (secs / 60) + " د " + (secs % 60) + " ث";
    }
}
