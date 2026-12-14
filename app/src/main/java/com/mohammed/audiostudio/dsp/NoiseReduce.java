package com.mohammed.audiostudio.dsp;

import java.util.Arrays;

/**
 * Noise reduction from a noise sample ("noise print"): learn the average spectrum of a part that
 * has only noise, then estimate in every frame how much of each frequency is voice and how much
 * is noise (decision-directed Wiener estimate, Ephraim–Malah style) and turn down only the noise
 * share. Soft gains instead of an on/off decision keep the body and tone of the voice; while
 * someone is talking the reduction is halved (the voice masks the noise anyway), gains open a
 * little early (look-ahead) so first consonants are not clipped, and close slowly afterwards.
 */
public final class NoiseReduce extends BlockFx {
    public static final int N = 2048, HOP = N / 4, BINS = N / 2 + 1;
    private static final int LOOK = 3; // frames of look-ahead (32 ms)

    /** Average noise power per frequency bin, in dB. */
    public static final class Profile {
        public final float[] db;

        public Profile(float[] db) { this.db = db; }

        /** Overall noise level in dBFS RMS (for the gate). */
        public float levelDb() {
            double sum = 0;
            for (float v : db) sum += Math.pow(10, v / 10);
            // Mean power per bin -> time-domain RMS for a Hann-windowed frame.
            double rms = Math.sqrt(2 * sum / ((double) N * N * 0.375));
            return Dsp.gainToDb(rms);
        }
    }

    /**
     * Learn a profile. If onlyQuiet is true, only the quietest frames are used (automatic mode on
     * audio that also contains speech); otherwise all frames are (a part the user marked as noise).
     */
    public static Profile learn(float[] x, boolean onlyQuiet) {
        Fft fft = new Fft(N);
        float[] win = hann();
        int frames = Math.max(0, (x.length - N) / HOP + 1);
        if (frames == 0) return null;
        float[][] pow = new float[frames][];
        float[] energy = new float[frames];
        float[] re = new float[N], im = new float[N];
        for (int f = 0; f < frames; f++) {
            for (int i = 0; i < N; i++) { re[i] = x[f * HOP + i] * win[i]; im[i] = 0f; }
            fft.forward(re, im);
            float[] p = new float[BINS];
            double e = 0;
            for (int k = 0; k < BINS; k++) { p[k] = re[k] * re[k] + im[k] * im[k]; e += p[k]; }
            pow[f] = p;
            energy[f] = (float) e;
        }
        float limit = Float.MAX_VALUE;
        if (onlyQuiet) {
            float[] s = energy.clone();
            Arrays.sort(s);
            limit = s[Math.max(0, (int) (s.length * 0.15f))];
        }
        double[] acc = new double[BINS];
        int used = 0;
        for (int f = 0; f < frames; f++) {
            if (energy[f] > limit) continue;
            if (energy[f] <= 0) continue; // digital silence tells nothing
            for (int k = 0; k < BINS; k++) acc[k] += pow[f][k];
            used++;
        }
        if (used == 0) return null;
        float[] db = new float[BINS];
        for (int k = 0; k < BINS; k++) db[k] = (float) (10 * Math.log10(acc[k] / used + 1e-20));
        return new Profile(db);
    }

    private static float[] hann() {
        float[] w = new float[N];
        for (int i = 0; i < N; i++) w[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / N));
        return w;
    }

    private static final float ALPHA = 0.98f;      // decision-directed smoothing
    private static final float PROTECT = 0.5f;     // share of the reduction kept off during speech

    private final Fft fft = new Fft(N);
    private final float[] win = new float[N];
    private final float[] frame = new float[N], acc = new float[N];
    private final float[] re = new float[N], im = new float[N];
    private final float[] noise = new float[BINS], prevS = new float[BINS];
    private final float floor, release, presenceFall;
    private final int bandLo, bandHi;
    private double noiseBand;
    private float presence;
    // Ring of the last LOOK+1 spectra and raw gains (look-ahead).
    private final float[][] specRe = new float[LOOK + 1][BINS], specIm = new float[LOOK + 1][BINS], raw = new float[LOOK + 1][BINS];
    private final float[] gain = new float[BINS], tmp = new float[BINS], dil = new float[BINS];
    private int ring;

    /**
     * @param reductionDb   how much to turn the noise down (positive, e.g. 12)
     * @param sensitivityDb 6 = noise as measured; higher treats more as noise, lower less
     */
    public NoiseReduce(Profile p, float reductionDb, float sensitivityDb, int sr) {
        super(HOP);
        for (int i = 0; i < N; i++) win[i] = (float) Math.sqrt(0.5 - 0.5 * Math.cos(2 * Math.PI * i / N));
        // The profile was measured with a full Hann window; we analyse with sqrt-Hann, whose
        // power is 0.5/0.375 times larger.
        double scale = 0.5 / 0.375 * Math.pow(10, (sensitivityDb - 6) / 10.0);
        for (int k = 0; k < BINS; k++) noise[k] = (float) Math.max(1e-20, Math.pow(10, p.db[k] / 10) * scale);
        floor = Dsp.dbToGain(-Math.abs(reductionDb));
        // Gain may fall by at most this factor per frame (about 150 ms to fully close).
        release = (float) Math.pow(floor, (double) HOP / (0.15 * sr));
        presenceFall = (float) Math.pow(0.1, (double) HOP / (0.25 * sr));
        bandLo = Math.max(1, Math.round(250f * N / sr));
        bandHi = Math.min(BINS - 1, Math.round(4000f * N / sr));
        for (int k = bandLo; k < bandHi; k++) noiseBand += noise[k];
        java.util.Arrays.fill(gain, 1f);
    }

    @Override protected int algorithmicLatency() { return N - HOP + LOOK * HOP; }

    @Override
    protected void processBlock(float[] in, float[] out) {
        System.arraycopy(frame, HOP, frame, 0, N - HOP);
        System.arraycopy(in, 0, frame, N - HOP, HOP);
        for (int i = 0; i < N; i++) { re[i] = frame[i] * win[i]; im[i] = 0f; }
        fft.forward(re, im);

        int cur = ring;
        // Is someone talking in this frame? (voice band clearly above the noise)
        double band = 0;
        for (int k = bandLo; k < bandHi; k++) band += re[k] * re[k] + im[k] * im[k];
        double snrDb = 10 * Math.log10(band / Math.max(1e-30, noiseBand) + 1e-12);
        float pNow = (float) Math.min(1, Math.max(0, (snrDb - 3) / 9));
        presence = Math.max(pNow, presence * presenceFall);
        float fl = (float) Math.pow(floor, 1 - PROTECT * presence);
        float[] r = raw[cur];
        for (int k = 0; k < BINS; k++) {
            specRe[cur][k] = re[k];
            specIm[cur][k] = im[k];
            float pw = re[k] * re[k] + im[k] * im[k];
            float post = pw / noise[k];
            float xi = ALPHA * prevS[k] / noise[k] + (1 - ALPHA) * Math.max(post - 1f, 0f);
            if (xi < 1e-3f) xi = 1e-3f;
            float g = Math.max(xi / (1f + xi), fl);
            prevS[k] = g * g * pw;
            r[k] = g;
        }
        // Frame we output now is LOOK frames old; open early if any newer frame needs it.
        int out0 = (cur + 1) % (LOOK + 1);
        for (int k = 0; k < BINS; k++) {
            float g = raw[0][k];
            for (int j = 1; j <= LOOK; j++) g = Math.max(g, raw[j][k]);
            tmp[k] = g;
        }
        // Keep the skirts of each harmonic (±1 bin), then a light smoothing.
        for (int k = 0; k < BINS; k++) {
            float g = tmp[k];
            if (k > 0) g = Math.max(g, tmp[k - 1]);
            if (k < BINS - 1) g = Math.max(g, tmp[k + 1]);
            dil[k] = g;
        }
        for (int k = 0; k < BINS; k++) {
            float g = (k == 0 || k == BINS - 1) ? dil[k] : 0.25f * dil[k - 1] + 0.5f * dil[k] + 0.25f * dil[k + 1];
            gain[k] = Math.max(g, gain[k] * release);
        }
        for (int k = 0; k < BINS; k++) { re[k] = specRe[out0][k] * gain[k]; im[k] = specIm[out0][k] * gain[k]; }
        for (int k = 1; k < BINS - 1; k++) { re[N - k] = re[k]; im[N - k] = -im[k]; }
        im[0] = 0f; im[BINS - 1] = 0f;
        fft.inverse(re, im);
        for (int i = 0; i < N; i++) acc[i] += re[i] * win[i] * 0.5f;
        System.arraycopy(acc, 0, out, 0, HOP);
        System.arraycopy(acc, HOP, acc, 0, N - HOP);
        java.util.Arrays.fill(acc, N - HOP, N, 0f);
        ring = out0;
    }
}
