package com.mohammed.audiostudio.dsp;

import java.util.Arrays;

/**
 * ITU-R BS.1770 integrated loudness (mono, streaming) and a streaming look-ahead peak limiter,
 * used to bring a mix to a target such as -14 LUFS with a -1 dB ceiling.
 */
public final class Loudness {
    private Loudness() {}

    /** Streaming integrated-loudness meter. Memory grows by one double per 100 ms. */
    public static final class Meter {
        private final double[] s1, s2;
        private double x1, x2, y1, y2, z1, z2, w1, w2;
        private final int sub;
        private double subSum;
        private int subCount;
        private double[] subs = new double[256];
        private int nSubs;

        public Meter(int sr) {
            s1 = shelf(sr);
            s2 = highpass(sr);
            sub = Math.max(1, Math.round(sr * 0.1f));
        }

        public void add(float[] buf, int off, int n) {
            for (int i = off; i < off + n; i++) {
                double v = buf[i];
                double a = s1[0] * v + s1[1] * x1 + s1[2] * x2 - s1[3] * y1 - s1[4] * y2;
                x2 = x1; x1 = v; y2 = y1; y1 = a;
                double b = s2[0] * a + s2[1] * z1 + s2[2] * z2 - s2[3] * w1 - s2[4] * w2;
                z2 = z1; z1 = a; w2 = w1; w1 = b;
                subSum += b * b;
                if (++subCount == sub) {
                    if (nSubs == subs.length) subs = Arrays.copyOf(subs, nSubs * 2);
                    subs[nSubs++] = subSum;
                    subSum = 0; subCount = 0;
                }
            }
        }

        /** Integrated loudness in LUFS, or -70 when silent. */
        public float integrated() {
            int blocks = nSubs - 3;
            if (blocks <= 0) {
                // Shorter than one 400 ms block: use what we have.
                double s = subSum; long cnt = subCount;
                for (int i = 0; i < nSubs; i++) { s += subs[i]; cnt += sub; }
                if (cnt == 0 || s <= 0) return -70f;
                float l = (float) (-0.691 + 10 * Math.log10(s / cnt));
                return Math.max(-70f, l);
            }
            double[] z = new double[blocks];
            for (int b = 0; b < blocks; b++) z[b] = (subs[b] + subs[b + 1] + subs[b + 2] + subs[b + 3]) / (4.0 * sub);
            double absGate = Math.pow(10, (-70 + 0.691) / 10);
            double sum = 0; int cnt = 0;
            for (double v : z) if (v > absGate) { sum += v; cnt++; }
            if (cnt == 0) return -70f;
            double rel = sum / cnt * 0.1; // -10 LU relative gate
            sum = 0; cnt = 0;
            for (double v : z) if (v > absGate && v > rel) { sum += v; cnt++; }
            if (cnt == 0) return -70f;
            return (float) (-0.691 + 10 * Math.log10(sum / cnt));
        }
    }

    /** Streaming look-ahead peak limiter. Latency is reported by latency(). */
    public static final class Limiter extends BlockFx {
        private final float ceil, rel;
        private final int h, d;
        private final float[] req, sRing, delay;
        private final long[] dq;
        private int dqHead, dqSize;
        private long idx;
        private int sPos, dPos;
        private double sSum;
        private float s = 1f;
        private float gain = 1f;

        public Limiter(int sr, float ceilingDb) {
            super(256);
            ceil = Dsp.dbToGain(ceilingDb);
            h = Math.max(2, Math.round(sr * 0.0015f));
            d = h + h / 2;
            rel = (float) (1 - Math.exp(-1.0 / (sr * 0.08)));
            req = new float[2 * h + 1];
            dq = new long[2 * h + 2];
            sRing = new float[h + 1];
            Arrays.fill(sRing, 1f);
            sSum = h + 1;
            delay = new float[d];
        }

        /** Gain applied to the input before limiting. */
        public void setInputGain(float g) { gain = g; }

        @Override
        protected int algorithmicLatency() { return d; }

        @Override
        protected void processBlock(float[] in, float[] out) {
            int rl = req.length;
            for (int i = 0; i < block; i++) {
                float x = in[i] * gain;
                float a = Math.abs(x);
                float r = a > ceil ? ceil / a : 1f;
                int slot = (int) (idx % rl);
                req[slot] = r;
                // Monotonic deque of indices: minimum of the last 2h+1 requirements.
                int cap = dq.length;
                while (dqSize > 0 && req[(int) (dq[(dqHead + dqSize - 1) % cap] % rl)] >= r) dqSize--;
                dq[(dqHead + dqSize) % cap] = idx;
                dqSize++;
                while (idx - dq[dqHead] > 2L * h) { dqHead = (dqHead + 1) % cap; dqSize--; }
                float m = req[(int) (dq[dqHead] % rl)];

                s = m < s ? m : s + (m - s) * rel;
                sSum += s - sRing[sPos];
                sRing[sPos] = s;
                if (++sPos == sRing.length) sPos = 0;
                float g = (float) (sSum / sRing.length);

                float delayed = delay[dPos];
                delay[dPos] = x;
                if (++dPos == d) dPos = 0;
                float v = delayed * g;
                if (v > ceil) v = ceil; else if (v < -ceil) v = -ceil;
                out[i] = v;
                idx++;
            }
        }

    }

    /** Integrated loudness of a buffer. */
    public static float integrated(float[] x, int sr) {
        Meter m = new Meter(sr);
        m.add(x, 0, x.length);
        return m.integrated();
    }

    /** Bring a buffer to targetLufs with a peak ceiling. Returns the loudness before. */
    public static float normalize(float[] x, int sr, float targetLufs, float ceilingDb) {
        float measured = integrated(x, sr);
        if (measured <= -69.9f) return measured;
        float now = measured;
        for (int pass = 0; pass < 3; pass++) {
            float gainDb = Math.max(-30f, Math.min(30f, targetLufs - now));
            if (Math.abs(gainDb) < 0.2f) break;
            Limiter lim = new Limiter(sr, ceilingDb);
            lim.setInputGain(Dsp.dbToGain(gainDb));
            float[] y = BlockFx.runArray(lim, x, Progress.NONE);
            System.arraycopy(y, 0, x, 0, x.length);
            now = integrated(x, sr);
        }
        return measured;
    }

    static double[] shelf(int fs) {
        double g = 3.999843853973347, q = 0.7071752369554196, fc = 1681.974450955533;
        double a = Math.pow(10, g / 40), w0 = 2 * Math.PI * fc / fs, alpha = Math.sin(w0) / (2 * q), c = Math.cos(w0);
        double sa = Math.sqrt(a);
        double b0 = a * ((a + 1) + (a - 1) * c + 2 * sa * alpha);
        double b1 = -2 * a * ((a - 1) + (a + 1) * c);
        double b2 = a * ((a + 1) + (a - 1) * c - 2 * sa * alpha);
        double a0 = (a + 1) - (a - 1) * c + 2 * sa * alpha;
        double a1 = 2 * ((a - 1) - (a + 1) * c);
        double a2 = (a + 1) - (a - 1) * c - 2 * sa * alpha;
        return new double[]{b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
    }

    static double[] highpass(int fs) {
        double q = 0.5003270373238773, fc = 38.13547087602444;
        double w0 = 2 * Math.PI * fc / fs, alpha = Math.sin(w0) / (2 * q), c = Math.cos(w0);
        double b0 = (1 + c) / 2, b1 = -(1 + c), b2 = (1 + c) / 2;
        double a0 = 1 + alpha, a1 = -2 * c, a2 = 1 - alpha;
        return new double[]{b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
    }
}
