package com.mohammed.audiostudio.dsp;

import java.util.function.DoubleUnaryOperator;

/** Time-domain pitch-synchronous overlap-add (TD-PSOLA). */
public final class Psola {
    private Psola() {}

    /**
     * @param x        input
     * @param m        pitch marks of x
     * @param duration output length / input length
     * @param alpha    pitch factor as a function of the output sample index (voiced parts only)
     * @param outLen   output length
     */
    public static float[] synth(float[] x, Pitch.Marks m, double duration, DoubleUnaryOperator alpha, int outLen, int sr) {
        float[] out = new float[outLen];
        float[] wsum = new float[outLen];
        if (m.n == 0) return out;
        int maxHalf = sr / 40; // 25 ms
        int i = 0;
        double ts = m.pos[0] * duration;
        while (ts < outLen) {
            double ta = ts / duration;
            while (i + 1 < m.n && Math.abs(m.pos[i + 1] - ta) <= Math.abs(m.pos[i] - ta)) i++;
            int a = m.pos[i];
            int pl = i > 0 ? a - m.pos[i - 1] : (i + 1 < m.n ? m.pos[i + 1] - a : sr / 100);
            int pr = i + 1 < m.n ? m.pos[i + 1] - a : pl;
            pl = Math.max(2, Math.min(maxHalf, pl));
            pr = Math.max(2, Math.min(maxHalf, pr));
            int center = (int) Math.round(ts);
            for (int k = -pl; k <= pr; k++) {
                int o = center + k, s = a + k;
                if (o < 0 || o >= outLen) continue;
                float w = k <= 0 ? (float) (0.5 - 0.5 * Math.cos(Math.PI * (k + pl) / pl))
                        : (float) (0.5 + 0.5 * Math.cos(Math.PI * k / pr));
                float v = s >= 0 && s < x.length ? x[s] : 0f;
                out[o] += v * w;
                wsum[o] += w;
            }
            double step = pr;
            if (m.voiced[i]) step = pr / Math.max(0.25, Math.min(4.0, alpha.applyAsDouble(ts)));
            ts += Math.max(1.0, step);
        }
        for (int k = 0; k < outLen; k++) if (wsum[k] > 1f) out[k] /= wsum[k];
        return out;
    }
}
