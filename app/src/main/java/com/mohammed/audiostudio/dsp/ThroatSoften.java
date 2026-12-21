package com.mohammed.audiostudio.dsp;

import java.util.Arrays;

/**
 * Makes a throaty ("pressed", from-the-larynx) voice easier to listen to, without changing who is
 * speaking. Three gentle things, all scaled by one strength:
 * <ol>
 *   <li>Throat band: the 1/3-octave area between 300 and 1000 Hz that sticks out most in this
 *       voice is turned down a little, and more at the moments it takes over.</li>
 *   <li>Edge band: the same for the hard ringing between 2 and 3.5 kHz.</li>
 *   <li>Glottal attacks: the sudden pushes inside words (hamza, ع, creaky pulses) are rounded off.
 *       Only the part below about 2 kHz is touched, so ت ك س keep their clarity.</li>
 * </ol>
 * The bands are measured on a sample of the voice, see {@link #analyze}.
 */
public final class ThroatSoften extends BlockFx {

    /** What was measured in the voice. */
    public static final class Profile {
        public float throatHz = 500f, edgeHz = 2700f;
        /** How far the band sticks out compared with an average voice (dB, 0..8). */
        public float throatExcess = 2f, edgeExcess = 2f;
        /** Usual level of the band relative to the whole voice (dB). */
        public float throatRel = -5f, edgeRel = -22f;
        /** Level below which it is not speech (dBFS). */
        public float floorDb = -55f;
    }

    private static final int LOOK = 96; // 2 ms at 48 kHz: the gain is ready when the attack comes

    private final Band throat, edge;
    private final boolean attacks;
    private final float maxAttackDb;
    private final double lpK, fastA, fastR, slowA, slowR, gA, gR, lvK;
    private final float[] delay = new float[LOOK];
    private int dp;
    private double lpDet, lpSig, fast = 1e-10, slow = 1e-10, attDb, total = 1e-10;
    private final double floorPow;

    /** @param strength 0..1 */
    public ThroatSoften(int sr, Profile p, float strength, boolean softenAttacks) {
        super(256);
        float s = Math.max(0f, Math.min(1f, strength));
        throat = new Band(sr, p.throatHz, 1.0, s * (2f + 0.5f * p.throatExcess), 5f * s, p.throatRel);
        edge = new Band(sr, p.edgeHz, 1.2, s * (1f + 0.4f * p.edgeExcess), 4f * s, p.edgeRel);
        attacks = softenAttacks;
        maxAttackDb = 9f * s;
        lpK = 1 - Math.exp(-2 * Math.PI * 2000 / sr);
        fastA = coef(sr, 0.5); fastR = coef(sr, 14);
        slowA = coef(sr, 30); slowR = coef(sr, 30);
        gA = coef(sr, 0.7); gR = coef(sr, 18);
        lvK = coef(sr, 25);
        floorPow = Math.pow(10, p.floorDb / 10);
    }

    private static double coef(int sr, double ms) { return Math.exp(-1000.0 / (sr * ms)); }

    @Override protected int algorithmicLatency() { return LOOK; }

    @Override
    protected void processBlock(float[] in, float[] out) {
        for (int i = 0; i < block; i++) {
            float ahead = in[i];
            float x = delay[dp];
            delay[dp] = ahead;
            if (++dp == LOOK) dp = 0;

            double y = x;
            if (attacks) {
                lpDet += lpK * (ahead - lpDet);
                double e = lpDet * lpDet;
                fast = e > fast ? fastA * fast + (1 - fastA) * e : fastR * fast + (1 - fastR) * e;
                slow = e > slow ? slowA * slow + (1 - slowA) * e : slowR * slow + (1 - slowR) * e;
                double want = 0;
                if (fast > floorPow) {
                    // In a steady vowel fast sits a few dB above slow; only a jump beyond that counts.
                    double jump = 10 * Math.log10(fast / Math.max(slow, floorPow)) - 7;
                    want = Math.max(0, Math.min(maxAttackDb, jump * 0.6));
                }
                attDb = want > attDb ? gA * attDb + (1 - gA) * want : gR * attDb + (1 - gR) * want;
                lpSig += lpK * (x - lpSig);
                if (attDb > 0.02) y -= (1 - Math.pow(10, -attDb / 20)) * lpSig;
            }
            total = lvK * total + (1 - lvK) * x * x;
            boolean speech = total > floorPow;
            double cut = throat.step(x, total, speech) + edge.step(x, total, speech);
            out[i] = (float) (y - cut);
        }
    }

    /** One band turned down by a fixed amount plus a part that follows the voice. */
    private static final class Band {
        private final double[] k;
        private final double det, atk, rel, slope = 0.7;
        private final float base, maxDyn, usual;
        private double x1, x2, y1, y2, env = 1e-12, red;

        Band(int sr, float hz, double q, float baseDb, float maxDynDb, float usualRel) {
            double w0 = 2 * Math.PI * hz / sr, alpha = Math.sin(w0) / (2 * q), a0 = 1 + alpha;
            k = new double[]{alpha / a0, -2 * Math.cos(w0) / a0, (1 - alpha) / a0};
            base = baseDb; maxDyn = maxDynDb; usual = usualRel;
            det = coef(sr, 25); atk = coef(sr, 15); rel = coef(sr, 90);
            red = baseDb;
        }

        /** Returns what has to be taken away from the signal. Zero phase at the centre. */
        double step(double x, double total, boolean speech) {
            double b = k[0] * (x - x2) - k[1] * y1 - k[2] * y2;
            x2 = x1; x1 = x; y2 = y1; y1 = b;
            env = det * env + (1 - det) * b * b;
            double want = base;
            if (speech) {
                double over = 10 * Math.log10((env + 1e-14) / total) - usual;
                if (over > 0) want += Math.min(maxDyn, over * slope);
            }
            red = want > red ? atk * red + (1 - atk) * want : rel * red + (1 - rel) * want;
            return (1 - Math.pow(10, -red / 20)) * b;
        }
    }

    // ------------------------------------------------------------------ measuring the voice

    private static final float[] HZ = {125, 160, 200, 250, 315, 400, 500, 630, 800, 1000, 1250, 1600, 2000, 2500, 3150, 4000, 5000};
    /** Rounded shape of an average speaking voice (dB, only differences matter). */
    private static final float[] TYPICAL = {57, 57, 60, 60, 59, 62, 62, 60, 57, 54, 53, 52, 49, 48, 47, 46, 45};

    public static Profile analyze(float[] x, int sr) {
        Profile p = new Profile();
        int n = 4096, hop = 2048;
        int frames = (x.length - n) / hop + 1;
        if (x.length < sr || frames < 8) return p;
        float speech = Dynamics.speechLevel(x, sr);
        p.floorDb = speech - 25f;
        Fft fft = new Fft(n);
        double[] sum = new double[HZ.length];
        float[] re = new float[n], im = new float[n];
        int used = 0;
        for (int f = 0; f < frames; f++) {
            double e = 0;
            for (int i = 0; i < n; i++) {
                float v = x[f * hop + i];
                e += v * v;
                re[i] = (float) (v * (0.5 - 0.5 * Math.cos(2 * Math.PI * i / n)));
                im[i] = 0f;
            }
            if (Dsp.gainToDb(Math.sqrt(e / n)) < speech - 12f) continue;
            fft.forward(re, im);
            used++;
            for (int b = 0; b < HZ.length; b++) {
                int lo = (int) Math.ceil(HZ[b] / 1.1225 * n / sr), hi = (int) Math.floor(HZ[b] * 1.1225 * n / sr);
                double s = 0;
                for (int k = lo; k <= Math.max(lo, hi); k++) s += re[k] * re[k] + im[k] * im[k];
                sum[b] += s;
            }
        }
        if (used < 8) return p;
        double[] d = new double[HZ.length];
        for (int b = 0; b < d.length; b++) d[b] = 10 * Math.log10(sum[b] / used + 1e-12) - TYPICAL[b];
        // Smooth over neighbours, so one strong harmonic is not mistaken for the throat.
        double[] sm = new double[d.length];
        for (int b = 0; b < d.length; b++) {
            double a = d[Math.max(0, b - 1)], c = d[Math.min(d.length - 1, b + 1)];
            sm[b] = (a + 2 * d[b] + c) / 4;
        }
        double[] sorted = sm.clone();
        Arrays.sort(sorted);
        double mid = sorted[sorted.length / 2];
        int t = strongest(sm, 300, 1000), g = strongest(sm, 2000, 3200);
        p.throatHz = HZ[t];
        p.edgeHz = HZ[g];
        p.throatExcess = (float) Math.max(0, Math.min(8, sm[t] - mid));
        p.edgeExcess = (float) Math.max(0, Math.min(8, sm[g] - mid));
        p.throatRel = usual(x, sr, p.throatHz, 1.0, p.floorDb);
        p.edgeRel = usual(x, sr, p.edgeHz, 1.2, p.floorDb);
        return p;
    }

    private static int strongest(double[] v, float from, float to) {
        int best = -1;
        for (int b = 0; b < v.length; b++)
            if (HZ[b] >= from && HZ[b] <= to && (best < 0 || v[b] > v[best])) best = b;
        return best;
    }

    /** Median level of a band relative to the whole voice while speaking. */
    private static float usual(float[] x, int sr, float hz, double q, float floorDb) {
        double w0 = 2 * Math.PI * hz / sr, alpha = Math.sin(w0) / (2 * q), a0 = 1 + alpha;
        float[] b = Biquad.run(x, new double[]{alpha / a0, 0, -alpha / a0, -2 * Math.cos(w0) / a0, (1 - alpha) / a0});
        int w = sr / 40, frames = x.length / w, m = 0;
        float[] r = new float[frames];
        for (int f = 0; f < frames; f++) {
            double e = 0, eb = 0;
            for (int i = f * w; i < (f + 1) * w; i++) { e += x[i] * x[i]; eb += b[i] * b[i]; }
            if (10 * Math.log10(e / w + 1e-12) > floorDb) r[m++] = (float) (10 * Math.log10((eb + 1e-12) / (e + 1e-12)));
        }
        if (m == 0) return -10f;
        Arrays.sort(r, 0, m);
        return r[m / 2];
    }

    /**
     * The effect with most of the lost level given back, so it is not just "quieter". Not all of
     * it: that would lift the highs and the room noise.
     */
    public static BlockFx create(int sr, float strength, boolean softenAttacks, float[] sample) {
        Profile p = analyze(sample, sr);
        float makeup = Math.min(3f, 0.6f * Dynamics.matchMakeup(sr, sample, () -> new ThroatSoften(sr, p, strength, softenAttacks)));
        return makeup < 0.1f ? new ThroatSoften(sr, p, strength, softenAttacks)
                : new Dynamics.Chain(new ThroatSoften(sr, p, strength, softenAttacks), new Dynamics.Gain(makeup));
    }
}
