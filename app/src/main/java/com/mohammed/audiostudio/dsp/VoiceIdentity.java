package com.mohammed.audiostudio.dsp;

import java.util.Arrays;
import java.util.Random;

/**
 * Voice identity changer for spoken voice (streaming).
 *
 * <p>Works in the STFT domain. Each frame is split into a smooth spectral envelope (cepstral
 * smoothing, which carries the formants: the size and shape of the vocal tract) and a flat
 * excitation (which carries the pitch). The excitation is pitch shifted with the
 * Laroche–Dolson peak/phase-rotation method, the envelope is warped independently by the
 * formant factor, and a slow pseudo-random pitch contour (seeded, so the same project always
 * sounds the same) is added so a single fixed shift cannot simply be undone.
 */
public final class VoiceIdentity extends BlockFx {

    public static final class Params {
        /** Pitch shift in semitones. Negative = deeper. */
        public float pitch = -2f;
        /** Formant factor. Below 1 = bigger vocal tract (deeper timbre), above 1 = smaller. */
        public float formant = 0.92f;
        /** Depth of the slow random pitch contour in semitones. */
        public float variation = 0.4f;
        /** Spectral tilt in dB per octave around 1 kHz. Negative = darker. */
        public float tilt = 0f;
        /** Seed of the random contour. Keep it stable per project. */
        public long seed = 1L;

        public Params copy() {
            Params p = new Params();
            p.pitch = pitch; p.formant = formant; p.variation = variation; p.tilt = tilt; p.seed = seed;
            return p;
        }
    }

    private final int n, hop, half, sr, lifter;
    private final Fft fft;
    private final float[] win;
    private final float formant;
    private final Params p;
    private final double f1, f2, f3, ph1, ph2, ph3;
    private final float[] tiltGain;

    private final float[] frame, acc;
    private final float[] re, im, cre, cim, mag, phs, prevPhs, logEnv, inst, yMag, yPh;
    private int[] peaks, prevPeaks;
    private float[] rots, prevRots;
    private int nPrev;
    private long frameIndex;
    private double pin = 1e-9, pout = 1e-9;
    private float agc = 1f;

    public VoiceIdentity(int sr, Params params) {
        this(sr, params, sr >= 32000 ? 2048 : 1024);
    }

    private VoiceIdentity(int sr, Params params, int n) {
        super(n / 4);
        this.n = n;
        this.hop = n / 4;
        this.half = n / 2;
        this.sr = sr;
        this.p = params.copy();
        fft = new Fft(n);
        win = new float[n];
        for (int i = 0; i < n; i++) win[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / n));
        lifter = Math.max(8, Math.round(sr * 0.0012f));
        formant = Math.max(0.5f, Math.min(2f, p.formant));

        Random rnd = new Random(p.seed * 7919L + 17L);
        f1 = 0.25 + 0.35 * rnd.nextDouble(); f2 = 0.8 + 0.8 * rnd.nextDouble(); f3 = 2.0 + 1.5 * rnd.nextDouble();
        ph1 = 2 * Math.PI * rnd.nextDouble(); ph2 = 2 * Math.PI * rnd.nextDouble(); ph3 = 2 * Math.PI * rnd.nextDouble();

        tiltGain = new float[half + 1];
        for (int k = 0; k <= half; k++) {
            double f = Math.max(150.0, (double) k * sr / n);
            double db = p.tilt * (Math.log(f / 1000.0) / Math.log(2));
            tiltGain[k] = (float) Math.pow(10, Math.max(-18, Math.min(12, db)) / 20.0);
        }

        frame = new float[n];
        acc = new float[n];
        re = new float[n]; im = new float[n]; cre = new float[n]; cim = new float[n];
        mag = new float[half + 1]; phs = new float[half + 1]; prevPhs = new float[half + 1];
        logEnv = new float[half + 1]; inst = new float[half + 1];
        yMag = new float[half + 1]; yPh = new float[half + 1];
        peaks = new int[half]; prevPeaks = new int[half];
        rots = new float[half]; prevRots = new float[half];
    }

    @Override
    protected int algorithmicLatency() { return n - hop; }

    /** Convenience for whole buffers (previews, tests). */
    public static float[] process(float[] in, int sr, Params p, Progress progress) {
        return runArray(new VoiceIdentity(sr, p), in, progress);
    }

    @Override
    protected void processBlock(float[] in, float[] out) {
        System.arraycopy(frame, hop, frame, 0, n - hop);
        System.arraycopy(in, 0, frame, n - hop, hop);

        for (int i = 0; i < n; i++) { re[i] = frame[i] * win[i]; im[i] = 0f; }
        fft.forward(re, im);

        float maxMag = 0f;
        double ein = 0;
        for (int k = 0; k <= half; k++) {
            float m = (float) Math.hypot(re[k], im[k]);
            mag[k] = m;
            phs[k] = (float) Math.atan2(im[k], re[k]);
            if (m > maxMag) maxMag = m;
            ein += (double) m * m;
        }

        // Cepstral envelope.
        for (int k = 0; k <= half; k++) {
            float l = (float) Math.log(Math.max(mag[k], 1e-9f));
            cre[k] = l;
            if (k > 0 && k < half) cre[n - k] = l;
        }
        Arrays.fill(cim, 0f);
        fft.inverse(cre, cim);
        for (int i = lifter + 1; i < n - lifter; i++) cre[i] = 0f;
        Arrays.fill(cim, 0f);
        fft.forward(cre, cim);
        System.arraycopy(cre, 0, logEnv, 0, half + 1);

        // Instantaneous frequency (radians per sample).
        for (int k = 0; k <= half; k++) {
            double omega = 2 * Math.PI * k / n;
            double d = wrap(phs[k] - prevPhs[k] - omega * hop);
            inst[k] = (float) (omega + d / hop);
            prevPhs[k] = phs[k];
        }

        int nPeaks = 0;
        float thr = maxMag * 1e-4f;
        for (int k = 2; k <= half - 2; k++) {
            float m = mag[k];
            if (m > thr && m > mag[k - 1] && m >= mag[k + 1] && m > mag[k - 2] && m >= mag[k + 2]) peaks[nPeaks++] = k;
        }

        if (nPeaks == 0 && maxMag > 1e-7f) {
            // Flat spectrum (clicks, some noise): treat it as one region around the maximum.
            int best = 2;
            for (int k = 2; k <= half - 2; k++) if (mag[k] > mag[best]) best = k;
            peaks[nPeaks++] = best;
        }

        Arrays.fill(yMag, 0f);
        Arrays.fill(yPh, 0f);

        if (nPeaks > 0 && maxMag > 1e-7f) {
            double t = (double) frameIndex * hop / sr;
            double mod = p.variation * (0.5 * Math.sin(2 * Math.PI * f1 * t + ph1)
                    + 0.3 * Math.sin(2 * Math.PI * f2 * t + ph2)
                    + 0.2 * Math.sin(2 * Math.PI * f3 * t + ph3));
            double ratio = Math.pow(2, (p.pitch + mod) / 12.0);

            int prevIdx = 0;
            for (int pi = 0; pi < nPeaks; pi++) {
                int k0 = peaks[pi];
                int lo = pi == 0 ? 0 : minBetween(peaks[pi - 1], k0);
                int hi = pi == nPeaks - 1 ? half + 1 : minBetween(k0, peaks[pi + 1]);
                int shift = (int) Math.round(k0 * ratio) - k0;

                // Continue the phase rotation of the nearest peak of the previous frame.
                float rot = 0f;
                while (prevIdx + 1 < nPrev && Math.abs(prevPeaks[prevIdx + 1] - k0) <= Math.abs(prevPeaks[prevIdx] - k0)) prevIdx++;
                if (nPrev > 0 && Math.abs(prevPeaks[prevIdx] - k0) <= 3) rot = prevRots[prevIdx];
                rot = (float) wrap(rot + hop * inst[k0] * (ratio - 1.0));
                rots[pi] = rot;

                for (int k = lo; k < hi; k++) {
                    int m = k + shift;
                    if (m < 1 || m > half) continue;
                    double src = m / formant;
                    double le;
                    if (src >= half) le = logEnv[half];
                    else {
                        int i0 = (int) src;
                        double fr = src - i0;
                        le = logEnv[i0] * (1 - fr) + logEnv[i0 + 1] * fr;
                    }
                    float a = (float) (mag[k] * Math.exp(le - logEnv[k])) * tiltGain[m];
                    if (a > yMag[m]) { yMag[m] = a; yPh[m] = phs[k] + rot; }
                }
            }
        } else {
            nPeaks = 0;
        }

        int[] tp = prevPeaks; prevPeaks = peaks; peaks = tp;
        float[] tr = prevRots; prevRots = rots; rots = tr;
        nPrev = nPeaks;

        double eout = 0;
        for (int k = 0; k <= half; k++) {
            eout += (double) yMag[k] * yMag[k];
            re[k] = (float) (yMag[k] * Math.cos(yPh[k]));
            im[k] = (float) (yMag[k] * Math.sin(yPh[k]));
        }
        im[0] = 0f; im[half] = 0f;
        for (int k = 1; k < half; k++) { re[n - k] = re[k]; im[n - k] = -im[k]; }
        fft.inverse(re, im);

        final float olaNorm = 1f / 1.5f; // squared periodic Hann windows at 75% overlap
        for (int i = 0; i < n; i++) acc[i] += re[i] * win[i] * olaNorm;

        // Slow level match so formant moves do not change loudness.
        double a = Math.exp(-(double) hop / (0.4 * sr));
        pin = pin * a + ein * (1 - a);
        pout = pout * a + eout * (1 - a);
        float target = (float) Math.max(0.5, Math.min(2.0, Math.sqrt(pin / Math.max(pout, 1e-12))));
        float g0 = agc;
        for (int i = 0; i < hop; i++) {
            float g = g0 + (target - g0) * (i + 1) / hop;
            out[i] = acc[i] * g;
        }
        agc = target;

        System.arraycopy(acc, hop, acc, 0, n - hop);
        Arrays.fill(acc, n - hop, n, 0f);
        frameIndex++;
    }

    private int minBetween(int a, int b) {
        int best = a + 1;
        float bv = Float.MAX_VALUE;
        for (int k = a + 1; k <= b; k++) if (mag[k] < bv) { bv = mag[k]; best = k; }
        return best;
    }

    private static double wrap(double a) {
        a = (a + Math.PI) % (2 * Math.PI);
        if (a < 0) a += 2 * Math.PI;
        return a - Math.PI;
    }
}
