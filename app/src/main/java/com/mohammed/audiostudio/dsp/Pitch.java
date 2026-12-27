package com.mohammed.audiostudio.dsp;

import java.util.Arrays;

/** Pitch tracking (YIN) and pitch-mark placement for PSOLA. */
public final class Pitch {
    private static final int RATE = 16000;
    private static final float F_MIN = 65f, F_MAX = 450f;

    private Pitch() {}

    /** Pitch marks: analysis instants, one per period in voiced parts, every 10 ms elsewhere. */
    public static final class Marks {
        public final int[] pos;
        public final boolean[] voiced;
        public final int n;

        Marks(int[] pos, boolean[] voiced, int n) { this.pos = pos; this.voiced = voiced; this.n = n; }
    }

    /**
     * Fundamental frequency per frame (frame i is centred on sample i*hop). 0 = unvoiced.
     */
    public static float[] track(float[] x, int sr, int hop) { return track(x, sr, hop, F_MIN, F_MAX); }

    /** The same with other limits: singing goes much higher than speech. */
    public static float[] track(float[] x, int sr, int hop, float fMin, float fMax) {
        float[] d = sr == RATE ? x : Resampler.resample(x, sr, RATE, Progress.NONE);
        double scale = (double) RATE / sr;
        int frames = x.length / hop + 1;
        int w = 480;                                   // 30 ms window at 16 kHz
        int tauMin = Math.max(2, (int) (RATE / fMax)), tauMax = (int) (RATE / fMin);
        float[] f0 = new float[frames];
        float[] rms = new float[frames];
        double[] diff = new double[tauMax + 2];
        float maxRms = 0f;
        for (int i = 0; i < frames; i++) {
            int c = (int) Math.round(i * hop * scale);
            int s = c - (w + tauMax) / 2;
            double e = 0;
            for (int j = 0; j < w; j++) { float v = at(d, s + j); e += v * v; }
            rms[i] = (float) Math.sqrt(e / w);
            if (rms[i] > maxRms) maxRms = rms[i];
        }
        float silence = Math.max(1e-4f, maxRms * 0.0056f); // about -45 dB below the loudest frame
        for (int i = 0; i < frames; i++) {
            if (rms[i] < silence) continue;
            int c = (int) Math.round(i * hop * scale);
            int s = c - (w + tauMax) / 2;
            diff[0] = 0;
            for (int tau = 1; tau <= tauMax + 1; tau++) {
                double acc = 0;
                for (int j = 0; j < w; j++) {
                    float v = at(d, s + j) - at(d, s + j + tau);
                    acc += v * v;
                }
                diff[tau] = acc;
            }
            // Cumulative mean normalised difference.
            double run = 0;
            double[] cm = new double[tauMax + 2];
            cm[0] = 1;
            for (int tau = 1; tau <= tauMax + 1; tau++) {
                run += diff[tau];
                cm[tau] = run > 0 ? diff[tau] * tau / run : 1;
            }
            int best = -1;
            for (int tau = tauMin; tau <= tauMax; tau++) {
                if (cm[tau] < 0.15) {
                    while (tau + 1 <= tauMax && cm[tau + 1] < cm[tau]) tau++;
                    best = tau;
                    break;
                }
            }
            if (best < 0) {
                int g = tauMin;
                for (int tau = tauMin; tau <= tauMax; tau++) if (cm[tau] < cm[g]) g = tau;
                if (cm[g] < 0.35) best = g;
            }
            if (best < 0) continue;
            double a = cm[best - 1], b = cm[best], cc = cm[best + 1];
            double den = a - 2 * b + cc;
            double shift = Math.abs(den) > 1e-12 ? 0.5 * (a - cc) / den : 0;
            shift = Math.max(-1, Math.min(1, shift));
            f0[i] = (float) (RATE / (best + shift));
        }
        clean(f0);
        return f0;
    }

    private static float at(float[] a, int i) { return i >= 0 && i < a.length ? a[i] : 0f; }

    /** Remove octave jumps and very short voiced/unvoiced runs. */
    private static void clean(float[] f0) {
        int n = f0.length;
        // Fill single unvoiced holes.
        for (int i = 1; i < n - 1; i++) if (f0[i] == 0 && f0[i - 1] > 0 && f0[i + 1] > 0) f0[i] = (f0[i - 1] + f0[i + 1]) / 2;
        // Drop voiced runs shorter than 3 frames.
        for (int i = 0; i < n; ) {
            if (f0[i] == 0) { i++; continue; }
            int j = i;
            while (j < n && f0[j] > 0) j++;
            if (j - i < 3) for (int k = i; k < j; k++) f0[k] = 0;
            i = j;
        }
        // Octave correction against a running median of the run.
        float[] out = f0.clone();
        float[] win = new float[7];
        for (int i = 0; i < n; i++) {
            if (f0[i] == 0) continue;
            int m = 0;
            for (int k = i - 3; k <= i + 3; k++) if (k >= 0 && k < n && f0[k] > 0) win[m++] = f0[k];
            float[] sorted = Arrays.copyOf(win, m);
            Arrays.sort(sorted);
            float med = sorted[m / 2];
            float v = f0[i];
            if (v > med * 1.7f) v /= 2f;
            else if (v < med * 0.6f) v *= 2f;
            out[i] = v;
        }
        // Light median smoothing.
        for (int i = 0; i < n; i++) {
            if (out[i] == 0) { f0[i] = 0; continue; }
            float a = i > 0 && out[i - 1] > 0 ? out[i - 1] : out[i];
            float b = out[i];
            float c = i < n - 1 && out[i + 1] > 0 ? out[i + 1] : out[i];
            f0[i] = Math.max(Math.min(a, b), Math.min(Math.max(a, b), c));
        }
    }

    /** Place pitch marks on the positive peaks of the low-passed waveform. */
    public static Marks marks(float[] x, int sr, float[] f0, int hop) {
        int len = x.length;
        float[] lp = lowpass(x, sr, 900f);
        int cap = len / Math.max(1, (int) (sr / F_MAX)) + 16;
        int[] pos = new int[cap];
        boolean[] voiced = new boolean[cap];
        int n = 0;
        int unv = sr / 100;
        int t = 0;
        boolean prevVoiced = false;
        int prevPeriod = unv;
        while (t < len) {
            int fi = Math.min(f0.length - 1, Math.max(0, Math.round((float) t / hop)));
            float f = f0[fi];
            int m;
            boolean v;
            if (f > 0) {
                int per = Math.round(sr / f);
                int lo, hi;
                if (prevVoiced && n > 0) {
                    lo = pos[n - 1] + Math.round(per * 0.75f);
                    hi = pos[n - 1] + Math.round(per * 1.25f);
                } else {
                    lo = n > 0 ? Math.max(t, pos[n - 1] + per / 2) : t;
                    hi = lo + per;
                }
                hi = Math.min(hi, len - 1);
                if (lo >= len) break;
                m = lo;
                for (int k = lo; k <= hi; k++) if (lp[k] > lp[m]) m = k;
                v = true;
                prevPeriod = per;
            } else {
                m = n > 0 ? pos[n - 1] + (prevVoiced ? prevPeriod : unv) : 0;
                v = false;
            }
            if (m >= len) break;
            if (n > 0 && m <= pos[n - 1]) m = pos[n - 1] + 1;
            if (n == cap) {
                cap *= 2;
                pos = Arrays.copyOf(pos, cap);
                voiced = Arrays.copyOf(voiced, cap);
            }
            pos[n] = m;
            voiced[n] = v;
            n++;
            prevVoiced = v;
            t = m + 1;
        }
        return new Marks(pos, voiced, n);
    }

    /** Zero-phase 2nd order low-pass (forward and backward). */
    static float[] lowpass(float[] x, int sr, float fc) {
        double w0 = 2 * Math.PI * fc / sr, alpha = Math.sin(w0) / (2 * 0.707), c = Math.cos(w0);
        double b0 = (1 - c) / 2, b1 = 1 - c, b2 = (1 - c) / 2, a0 = 1 + alpha, a1 = -2 * c, a2 = 1 - alpha;
        double[] k = {b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
        float[] y = Biquad.run(x, k);
        float[] r = new float[y.length];
        for (int i = 0; i < y.length; i++) r[i] = y[y.length - 1 - i];
        r = Biquad.run(r, k);
        float[] o = new float[r.length];
        for (int i = 0; i < r.length; i++) o[i] = r[r.length - 1 - i];
        return o;
    }
}
