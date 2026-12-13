package com.mohammed.audiostudio.dsp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DspTest {
    private static final int SR = 48000;

    private static float[] sine(double hz, float amp, int n) {
        float[] x = new float[n];
        for (int i = 0; i < n; i++) x[i] = (float) (amp * Math.sin(2 * Math.PI * hz * i / SR));
        return x;
    }

    @Test public void voiceIdentityWithNoChangeIsTransparent() {
        float[] x = new float[SR];
        x[20000] = 1f;
        VoiceIdentity.Params p = new VoiceIdentity.Params();
        p.pitch = 0; p.formant = 1; p.variation = 0;
        float[] y = VoiceIdentity.process(x, SR, p, Progress.NONE);
        int best = 0;
        for (int i = 0; i < y.length; i++) if (Math.abs(y[i]) > Math.abs(y[best])) best = i;
        assertEquals(20000, best);
        assertEquals(1f, y[best], 0.02f);
    }

    @Test public void voiceIdentityShiftsPitch() {
        float[] x = sine(200, 0.3f, SR * 2);
        VoiceIdentity.Params p = new VoiceIdentity.Params();
        p.pitch = 12; p.formant = 1; p.variation = 0;
        float[] y = VoiceIdentity.process(x, SR, p, Progress.NONE);
        // Count zero crossings in the steady part: an octave up doubles them.
        int zx = 0, zy = 0;
        for (int i = SR / 2; i < SR + SR / 2; i++) {
            if ((x[i - 1] < 0) != (x[i] < 0)) zx++;
            if ((y[i - 1] < 0) != (y[i] < 0)) zy++;
        }
        assertEquals(2.0, (double) zy / zx, 0.1);
    }

    @Test public void gateKeepsLoudSignalAligned() {
        float[] x = sine(300, 0.5f, SR);
        NoiseGate.Params p = new NoiseGate.Params();
        p.thresholdDb = -60;
        float[] y = NoiseGate.process(x, SR, p, Progress.NONE);
        for (int i = SR / 4; i < SR; i++) assertEquals(x[i], y[i], 1e-3f);
    }

    @Test public void gateMutesQuietNoise() {
        float[] x = sine(300, 0.001f, SR);
        NoiseGate.Params p = new NoiseGate.Params();
        p.thresholdDb = -40; p.reductionDb = -40;
        float[] y = NoiseGate.process(x, SR, p, Progress.NONE);
        assertTrue(Dsp.rms(java.util.Arrays.copyOfRange(y, SR / 2, SR)) < 0.001 * 0.05);
    }

    @Test public void loudnessOfSineMatchesStandard() {
        // A 1 kHz sine at -20 dBFS reads about -23 LUFS (mono).
        float lufs = Loudness.integrated(sine(1000, 0.1f, SR * 3), SR);
        assertEquals(-23.0f, lufs, 0.3f);
    }

    @Test public void limiterRespectsCeiling() {
        float[] x = sine(100, 0.3f, SR);
        x[30000] = 1.6f;
        Loudness.Limiter l = new Loudness.Limiter(SR, -1f);
        float[] y = BlockFx.runArray(l, x, Progress.NONE);
        assertTrue(Dsp.peak(y) <= Dsp.dbToGain(-1f) + 1e-6f);
        assertEquals(x[10000], y[10000], 1e-4f);
    }

    @Test public void resamplerKeepsSine() {
        float[] x = sine(1000, 0.5f, SR);
        float[] y = Resampler.resample(x, SR, 44100, Progress.NONE);
        double e = 0, s = 0;
        for (int i = 1000; i < y.length - 1000; i++) {
            double ref = 0.5 * Math.sin(2 * Math.PI * 1000 * i / 44100.0);
            e += (y[i] - ref) * (y[i] - ref);
            s += ref * ref;
        }
        assertTrue(10 * Math.log10(e / s) < -60);
    }
}
