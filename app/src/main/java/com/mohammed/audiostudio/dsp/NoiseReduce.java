package com.mohammed.audiostudio.dsp;

import java.util.Arrays;

/**
 * Noise reduction from a noise sample ("noise print"): learn the average spectrum of a part that
 * has only noise, then estimate in every frame how much of each frequency is voice and how much
 * is noise (decision-directed Wiener estimate, Ephraim–Malah style) and turn down only the noise
 * share. Soft gains instead of an on/off decision keep the body and tone of the voice; while
 * someone is talking the user decides how much of the reduction is held back ("protect"), gains
 * open a little early (look-ahead) so first consonants are not clipped, and close slowly
 * afterwards.
 *
 * Several samples can be given when the noise changes along the recording: in every pause the
 * one that sounds like the noise there takes over. The level is followed too, so a fan that gets
 * a few dB louder than its sample is still removed.
 */
public final class NoiseReduce extends BlockFx {
    public static final int N = 2048, HOP = N / 4, BINS = N / 2 + 1;
    private static final int LOOK = 3; // frames of look-ahead (32 ms)

    /** Average noise power per frequency bin, in dB. */
    public static final class Profile {
        public final float[] db;
        /** Share of the sample that was left out because it did not sound like steady noise (0..1). */
        public final float dropped;

        public Profile(float[] db) { this(db, 0f); }

        Profile(float[] db, float dropped) { this.db = db; this.dropped = dropped; }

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
     * Learn a profile from a part the user marked as noise. Words or knocks inside the sample are
     * left out (frames clearly louder than the quiet part of the sample), because they would teach
     * the filter to remove the voice; Profile.dropped tells how much that was.
     */
    public static Profile learn(float[] x) {
        Fft fft = new Fft(N);
        float[] win = hann();
        int frames = Math.max(0, (x.length - N) / HOP + 1);
        if (frames == 0) return null;
        float[][] pow = new float[frames][];
        float[] level = new float[frames];
        float[] re = new float[N], im = new float[N];
        int lo = Math.round(250f * N / 48000f), hi = Math.round(6000f * N / 48000f);
        int sounding = 0;
        for (int f = 0; f < frames; f++) {
            for (int i = 0; i < N; i++) { re[i] = x[f * HOP + i] * win[i]; im[i] = 0f; }
            fft.forward(re, im);
            float[] p = new float[BINS];
            double e = 0, all = 0;
            for (int k = 0; k < BINS; k++) {
                p[k] = re[k] * re[k] + im[k] * im[k];
                all += p[k];
                if (k >= lo && k < hi) e += p[k];
            }
            if (all <= 0) continue; // digital silence tells nothing
            pow[sounding] = p;
            level[sounding++] = (float) (10 * Math.log10(e + 1e-20));
        }
        if (sounding == 0) return null;
        float[] sorted = Arrays.copyOf(level, sounding);
        Arrays.sort(sorted);
        float limit = sorted[sounding / 4] + STEADY_DB;
        double[] acc = new double[BINS];
        int used = 0;
        for (int f = 0; f < sounding; f++) {
            if (level[f] > limit) continue;
            for (int k = 0; k < BINS; k++) acc[k] += pow[f][k];
            used++;
        }
        float[] db = new float[BINS];
        for (int k = 0; k < BINS; k++) db[k] = (float) (10 * Math.log10(acc[k] / used + 1e-20));
        return new Profile(db, 1f - (float) used / sounding);
    }

    private static final float STEADY_DB = 5f;

    private static float[] hann() {
        float[] w = new float[N];
        for (int i = 0; i < N; i++) w[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / N));
        return w;
    }

    private static final float ALPHA = 0.98f;      // decision-directed smoothing
    private static final int BANDS = 18;
    private static final float MAX_DRIFT = 6f;     // how far the level may move from the sample, in dB

    private final Fft fft = new Fft(N);
    private final float[] win = new float[N];
    private final float[] frame = new float[N], acc = new float[N];
    private final float[] re = new float[N], im = new float[N];
    private final float[] noise = new float[BINS], prevS = new float[BINS];
    private final float floor, release, presenceFall, protect;
    private final int bandLo, bandHi;
    private float presence;
    // The samples: power per bin, and level per band in dB for telling them apart.
    private final float[][] prints, printBands;
    private final int[] edge = new int[BANDS + 1];
    private final float[] heard = new float[BANDS];
    private final float glide, hear;
    private int current;
    private float drift;
    private boolean first = true;
    // Ring of the last LOOK+1 spectra and raw gains (look-ahead).
    private final float[][] specRe = new float[LOOK + 1][BINS], specIm = new float[LOOK + 1][BINS], raw = new float[LOOK + 1][BINS];
    private final float[] gain = new float[BINS], tmp = new float[BINS], dil = new float[BINS];
    private int ring;

    /** One slider for the user: more reduction also means being stricter about what is noise. */
    public static NoiseReduce of(Profile[] samples, float reductionDb, float protect, int sr) {
        float strict = Math.max(0f, Math.min(1f, (reductionDb - 12f) / 18f));
        return new NoiseReduce(samples, reductionDb, 6f + 2.5f * strict, protect, sr);
    }

    /**
     * @param samples       one or more noise samples
     * @param reductionDb   how much to turn the noise down (positive, e.g. 12)
     * @param sensitivityDb 6 = noise as measured; higher treats more as noise, lower less
     * @param protect       share of the reduction held back while someone talks (0..1)
     */
    public NoiseReduce(Profile[] samples, float reductionDb, float sensitivityDb, float protect, int sr) {
        super(HOP);
        for (int i = 0; i < N; i++) win[i] = (float) Math.sqrt(0.5 - 0.5 * Math.cos(2 * Math.PI * i / N));
        this.protect = Math.max(0f, Math.min(1f, protect));
        // The profile was measured with a full Hann window; we analyse with sqrt-Hann, whose
        // power is 0.5/0.375 times larger.
        double window = 0.5 / 0.375, scale = window * Math.pow(10, (sensitivityDb - 6) / 10.0);
        // Bands from 120 Hz to 14 kHz, evenly spaced to the ear, at least 3 bins each.
        double lo = 120.0 * N / sr, hi = Math.min(BINS - 1, 14000.0 * N / sr);
        edge[0] = (int) Math.round(lo);
        for (int b = 1; b <= BANDS; b++)
            edge[b] = Math.max(edge[b - 1] + 3, (int) Math.round(lo * Math.pow(hi / lo, (double) b / BANDS)));
        prints = new float[samples.length][BINS];
        printBands = new float[samples.length][BANDS];
        for (int s = 0; s < samples.length; s++) {
            for (int k = 0; k < BINS; k++) prints[s][k] = (float) Math.max(1e-20, Math.pow(10, samples[s].db[k] / 10) * scale);
            for (int b = 0; b < BANDS; b++) printBands[s][b] = bandDb(prints[s], b) - (sensitivityDb - 6);
        }
        System.arraycopy(prints[0], 0, noise, 0, BINS);
        floor = Dsp.dbToGain(-Math.abs(reductionDb));
        // Gain may fall by at most this factor per frame (about 150 ms to fully close).
        release = (float) Math.pow(floor, (double) HOP / (0.15 * sr));
        presenceFall = (float) Math.pow(0.1, (double) HOP / (0.25 * sr));
        glide = (float) (1 - Math.exp(-(double) HOP / (0.12 * sr)));
        hear = (float) (1 - Math.exp(-(double) HOP / (0.10 * sr)));
        bandLo = Math.max(1, Math.round(250f * N / sr));
        bandHi = Math.min(BINS - 1, Math.round(4000f * N / sr));
        java.util.Arrays.fill(gain, 1f);
    }

    private float bandDb(float[] power, int b) {
        double s = 0;
        for (int k = edge[b]; k < edge[b + 1]; k++) s += power[k];
        return (float) (10 * Math.log10(s / (edge[b + 1] - edge[b]) + 1e-20));
    }

    /**
     * Does this moment sound like one of the samples (same colour, about the same level)? Then
     * that sample is the noise from here on. Speech never has the colour of the noise, so nothing
     * moves while someone talks.
     */
    private void follow() {
        double sum = 0;
        for (int b = 0; b < BANDS; b++) {
            double s = 0;
            for (int k = edge[b]; k < edge[b + 1]; k++) s += re[k] * re[k] + im[k] * im[k];
            s /= edge[b + 1] - edge[b];
            // Averaged in dB, so a loud word before the pause is forgotten quickly.
            float now = (float) (10 * Math.log10(s + 1e-20));
            heard[b] = first ? now : heard[b] + hear * (now - heard[b]);
            sum += s;
        }
        if (sum <= 1e-12) { first = true; return; }   // nothing recorded here
        first = false;
        int best = -1;
        float bestScore = Float.MAX_VALUE, bestOff = 0;
        for (int s = 0; s < prints.length; s++) {
            float off = 0, dev = 0;
            for (int b = 0; b < BANDS; b++) off += heard[b] - printBands[s][b];
            off /= BANDS;
            for (int b = 0; b < BANDS; b++) {
                float d = heard[b] - printBands[s][b] - off;
                dev += d * d;
            }
            dev = (float) Math.sqrt(dev / BANDS);
            if (dev > 3f || Math.abs(off) > MAX_DRIFT + 2f) continue;
            float score = dev + 0.3f * Math.abs(off) - (s == current ? 0.7f : 0f);
            if (score < bestScore) { bestScore = score; best = s; bestOff = off; }
        }
        if (best < 0) return;
        if (best != current) { current = best; drift = bestOff; }
        else drift += (bestOff > drift ? 0.03f : 0.12f) * (bestOff - drift); // up slowly: a fading word is not noise
        drift = Math.max(-MAX_DRIFT, Math.min(MAX_DRIFT, drift));
        float g = (float) Math.pow(10, drift / 10);
        float[] p = prints[current];
        for (int k = 0; k < BINS; k++) noise[k] += glide * (p[k] * g - noise[k]);
    }

    @Override protected int algorithmicLatency() { return N - HOP + LOOK * HOP; }

    @Override
    protected void processBlock(float[] in, float[] out) {
        System.arraycopy(frame, HOP, frame, 0, N - HOP);
        System.arraycopy(in, 0, frame, N - HOP, HOP);
        for (int i = 0; i < N; i++) { re[i] = frame[i] * win[i]; im[i] = 0f; }
        fft.forward(re, im);
        follow();

        int cur = ring;
        // Is someone talking in this frame? (voice band clearly above the noise)
        double band = 0, noiseBand = 0;
        for (int k = bandLo; k < bandHi; k++) { band += re[k] * re[k] + im[k] * im[k]; noiseBand += noise[k]; }
        double snrDb = 10 * Math.log10(band / Math.max(1e-30, noiseBand) + 1e-12);
        float pNow = (float) Math.min(1, Math.max(0, (snrDb - 3) / 9));
        presence = Math.max(pNow, presence * presenceFall);
        float fl = (float) Math.pow(floor, 1 - protect * presence);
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
