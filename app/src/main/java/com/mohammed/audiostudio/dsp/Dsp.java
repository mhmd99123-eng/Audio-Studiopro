package com.mohammed.audiostudio.dsp;

/** Small sample utilities. */
public final class Dsp {
    private Dsp() {}

    public static double rms(float[] x) {
        if (x.length == 0) return 0;
        double s = 0;
        for (float v : x) s += (double) v * v;
        return Math.sqrt(s / x.length);
    }

    public static float peak(float[] x) {
        float p = 0f;
        for (float v : x) { float a = Math.abs(v); if (a > p) p = a; }
        return p;
    }

    public static float dbToGain(float db) { return (float) Math.pow(10, db / 20.0); }

    public static float gainToDb(double g) { return (float) (20 * Math.log10(Math.max(g, 1e-9))); }

    public static void gain(float[] x, float g) { for (int i = 0; i < x.length; i++) x[i] *= g; }

    /** Scale so the highest peak sits at targetDb (dBFS). Returns the applied gain in dB. */
    public static float normalizePeak(float[] x, float targetDb) {
        float p = peak(x);
        if (p < 1e-6f) return 0f;
        float g = dbToGain(targetDb) / p;
        gain(x, g);
        return gainToDb(g);
    }

    /** Sine-shaped fade gain for position t in [0,1]. */
    public static float fadeCurve(float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        return (float) Math.sin(t * Math.PI / 2);
    }

    public static void fadeIn(float[] x, int samples) {
        int n = Math.min(samples, x.length);
        for (int i = 0; i < n; i++) x[i] *= fadeCurve((float) i / n);
    }

    public static void fadeOut(float[] x, int samples) {
        int n = Math.min(samples, x.length);
        for (int i = 0; i < n; i++) x[x.length - 1 - i] *= fadeCurve((float) i / n);
    }

    /** Soft clip used only on the playback/export bus as a last safety net. */
    public static float softClip(float v) {
        if (v > 1f) return 1f;
        if (v < -1f) return -1f;
        float a = Math.abs(v);
        if (a < 0.9f) return v;
        float s = Math.signum(v);
        float over = (a - 0.9f) / 0.1f;
        return s * (0.9f + 0.1f * (float) Math.tanh(over));
    }
}
