package com.mohammed.audiostudio.dsp;

import java.util.Random;

/**
 * Voice identity changer for spoken voice.
 *
 * <p>Same idea as the "change gender" method of phonetics tools: the audio is first resampled
 * by the formant factor (this moves pitch and formants together, exactly like tape speed, so it
 * sounds natural), then TD-PSOLA puts the pitch where we want it and restores the duration.
 * Formants and pitch therefore move independently, and a slow seeded random pitch contour is
 * added so a single fixed shift cannot simply be undone.
 */
public final class VoiceIdentity implements OfflineFx {

    public static final class Params {
        /** Pitch shift in semitones. Negative = deeper. */
        public float pitch = -2f;
        /** Formant factor. Below 1 = bigger vocal tract (deeper timbre), above 1 = smaller. */
        public float formant = 0.92f;
        /** Depth of the slow random pitch contour in semitones. */
        public float variation = 0.4f;
        /** Brightness in dB-ish units (high shelf above 1.5 kHz). Negative = warmer. */
        public float tilt = 0f;
        /** Seed of the random contour. Keep it stable per project. */
        public long seed = 1L;

        public Params copy() {
            Params p = new Params();
            p.pitch = pitch; p.formant = formant; p.variation = variation; p.tilt = tilt; p.seed = seed;
            return p;
        }
    }

    private final int sr;
    private final Params p;
    private final double f1, f2, f3, ph1, ph2, ph3;

    public VoiceIdentity(int sr, Params params) {
        this.sr = sr;
        this.p = params.copy();
        Random rnd = new Random(p.seed * 7919L + 17L);
        f1 = 0.25 + 0.35 * rnd.nextDouble(); f2 = 0.8 + 0.8 * rnd.nextDouble(); f3 = 2.0 + 1.5 * rnd.nextDouble();
        ph1 = 2 * Math.PI * rnd.nextDouble(); ph2 = 2 * Math.PI * rnd.nextDouble(); ph3 = 2 * Math.PI * rnd.nextDouble();
    }

    @Override public double ratio() { return 1.0; }

    /** Semitone offset of the random contour at time t (seconds). */
    double contour(double t) {
        return p.variation * (0.5 * Math.sin(2 * Math.PI * f1 * t + ph1)
                + 0.3 * Math.sin(2 * Math.PI * f2 * t + ph2)
                + 0.2 * Math.sin(2 * Math.PI * f3 * t + ph3));
    }

    @Override
    public float[] process(float[] in, double startSec) {
        int n = in.length;
        if (n == 0) return new float[0];
        float formant = Math.max(0.7f, Math.min(1.4f, p.formant));
        // 1) Resample: played back at the original rate, pitch and formants move by `formant`.
        float[] y = Math.abs(formant - 1f) < 1e-3f ? in
                : Resampler.resample(in, sr, (int) Math.round(sr / formant), Progress.NONE);
        final double actualFormant = (double) n / Math.max(1, y.length);
        // 2) PSOLA: set the pitch and bring the duration back.
        int hop = sr / 100;
        float[] f0 = Pitch.track(y, sr, hop);
        Pitch.Marks marks = Pitch.marks(y, sr, f0, hop);
        double duration = (double) n / y.length;
        final double base = p.pitch;
        float[] out = Psola.synth(y, marks, duration, ts -> {
            double semis = base + contour(startSec + ts / sr);
            return Math.pow(2, semis / 12.0) / actualFormant;
        }, n, sr);
        // 3) Brightness.
        if (Math.abs(p.tilt) > 0.05f) out = Biquad.run(out, Biquad.highShelf(sr, 1500, p.tilt * 2.5));
        // 4) Keep the level of the input.
        double ein = Dsp.rms(in), eout = Dsp.rms(out);
        if (ein > 1e-6 && eout > 1e-6) Dsp.gain(out, (float) Math.max(0.5, Math.min(2.0, ein / eout)));
        return out;
    }

    /** Convenience for whole buffers (tests). */
    public static float[] process(float[] in, int sr, Params p, Progress progress) {
        return new VoiceIdentity(sr, p).process(in, 0);
    }
}
