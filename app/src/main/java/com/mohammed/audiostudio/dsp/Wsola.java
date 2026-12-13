package com.mohammed.audiostudio.dsp;

/** Tempo change without pitch change (waveform-similarity overlap-add). */
public final class Wsola {
    private Wsola() {}

    /** @param tempo 1.25 = 25% faster (shorter) */
    public static float[] stretch(float[] in, int sr, double tempo) {
        int outLen = (int) Math.round(in.length / tempo);
        if (Math.abs(tempo - 1.0) < 1e-6) return in.clone();
        int n = Math.round(0.03f * sr) & ~1;
        int h = n / 2;
        int tol = Math.round(0.010f * sr);
        float[] win = new float[n];
        for (int i = 0; i < n; i++) win[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / n));
        float[] out = new float[outLen + n];
        int prev = 0;
        for (int k = 0; ; k++) {
            int op = k * h;
            if (op >= outLen) break;
            int nominal = (int) Math.round(op * tempo);
            int pos;
            if (k == 0) pos = 0;
            else {
                int target = prev + h;      // natural continuation of the previous piece
                int best = nominal;
                double bestScore = -Double.MAX_VALUE;
                for (int d = -tol; d <= tol; d += 2) {
                    int cand = nominal + d;
                    if (cand < 0) continue;
                    double s = 0;
                    for (int j = 0; j < h; j += 4) s += get(in, target + j) * get(in, cand + j);
                    if (s > bestScore) { bestScore = s; best = cand; }
                }
                pos = best;
            }
            for (int j = 0; j < n; j++) out[op + j] += get(in, pos + j) * win[j];
            prev = pos;
        }
        float[] r = new float[outLen];
        System.arraycopy(out, 0, r, 0, outLen);
        return r;
    }

    private static float get(float[] a, int i) { return i >= 0 && i < a.length ? a[i] : 0f; }
}
