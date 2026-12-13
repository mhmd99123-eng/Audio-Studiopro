package com.mohammed.audiostudio.dsp;

import java.util.Arrays;

/**
 * Noise reduction from a noise sample ("noise print"), the classic studio method: learn the
 * average spectrum of a part that has only noise, then in every frame turn down each frequency
 * that is not clearly louder than that noise. Gains open a little early (look-ahead), close
 * slowly and are smoothed across neighbouring frequencies, which avoids "musical" artefacts.
 */
public final class NoiseReduce extends BlockFx {
    public static final int N = 2048, HOP = N / 4, BINS = N / 2 + 1;
    private static final int LOOK = 2; // frames of look-ahead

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

    private final Fft fft = new Fft(N);
    private final float[] win = new float[N];
    private final float[] frame = new float[N], acc = new float[N];
    private final float[] re = new float[N], im = new float[N];
    private final float[] thr = new float[BINS];
    private final float floor, release;
    private final int smoothBins;
    // Ring of the last LOOK+1 spectra and raw gains (look-ahead).
    private final float[][] specRe = new float[LOOK + 1][BINS], specIm = new float[LOOK + 1][BINS], raw = new float[LOOK + 1][BINS];
    private final float[] gain = new float[BINS], tmp = new float[BINS];
    private int ring;

    /**
     * @param reductionDb   how much to turn the noise down (positive, e.g. 12)
     * @param sensitivityDb how far above the noise a sound must be to be kept (e.g. 6)
     */
    public NoiseReduce(Profile p, float reductionDb, float sensitivityDb, int sr) {
        super(HOP);
        for (int i = 0; i < N; i++) win[i] = (float) Math.sqrt(0.5 - 0.5 * Math.cos(2 * Math.PI * i / N));
        for (int k = 0; k < BINS; k++) thr[k] = (float) Math.pow(10, (p.db[k] + sensitivityDb) / 10);
        floor = Dsp.dbToGain(-Math.abs(reductionDb));
        // Gain may fall by at most this factor per frame (about 120 ms to fully close).
        release = (float) Math.pow(floor, (double) HOP / (0.12 * sr));
        smoothBins = Math.max(1, Math.round(150f / ((float) sr / N))); // about ±150 Hz
        Arrays.fill(gain, 1f);
        // The profile was measured with a full Hann window; we analyse with sqrt-Hann, whose
        // power is 0.5/0.375 times larger.
        for (int k = 0; k < BINS; k++) thr[k] *= 0.5f / 0.375f;
    }

    @Override protected int algorithmicLatency() { return N - HOP + LOOK * HOP; }

    @Override
    protected void processBlock(float[] in, float[] out) {
        System.arraycopy(frame, HOP, frame, 0, N - HOP);
        System.arraycopy(in, 0, frame, N - HOP, HOP);
        for (int i = 0; i < N; i++) { re[i] = frame[i] * win[i]; im[i] = 0f; }
        fft.forward(re, im);

        int cur = ring;
        for (int k = 0; k < BINS; k++) {
            specRe[cur][k] = re[k];
            specIm[cur][k] = im[k];
            float p = re[k] * re[k] + im[k] * im[k];
            raw[cur][k] = p > thr[k] ? 1f : floor;
        }
        // Frame we output now is LOOK frames old.
        int out0 = (cur + 1) % (LOOK + 1);
        for (int k = 0; k < BINS; k++) {
            float g = raw[0][k];
            for (int j = 1; j <= LOOK; j++) g = Math.max(g, raw[j][k]);
            tmp[k] = g;
        }
        // Frequency smoothing (in dB) of the opening decision.
        for (int k = 0; k < BINS; k++) {
            int a = Math.max(0, k - smoothBins), b = Math.min(BINS - 1, k + smoothBins);
            double s = 0;
            for (int j = a; j <= b; j++) s += Math.log(tmp[j]);
            float g = (float) Math.exp(s / (b - a + 1));
            gain[k] = Math.max(g, gain[k] * release);
        }
        for (int k = 0; k < BINS; k++) { re[k] = specRe[out0][k] * gain[k]; im[k] = specIm[out0][k] * gain[k]; }
        for (int k = 1; k < BINS - 1; k++) { re[N - k] = re[k]; im[N - k] = -im[k]; }
        im[0] = 0f; im[BINS - 1] = 0f;
        fft.inverse(re, im);
        for (int i = 0; i < N; i++) acc[i] += re[i] * win[i] * 0.5f;
        System.arraycopy(acc, 0, out, 0, HOP);
        System.arraycopy(acc, HOP, acc, 0, N - HOP);
        Arrays.fill(acc, N - HOP, N, 0f);
        ring = out0;
    }
}
