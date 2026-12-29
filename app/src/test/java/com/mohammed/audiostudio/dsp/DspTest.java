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

    @Test public void psolaWithoutChangeIsTransparent() {
        float[] x = sine(140, 0.3f, SR * 2);
        VoiceIdentity.Params p = new VoiceIdentity.Params();
        p.pitch = 0; p.formant = 1; p.variation = 0;
        float[] y = VoiceIdentity.process(x, SR, p, Progress.NONE);
        double e = 0, s = 0;
        for (int i = SR / 4; i < SR + SR / 2; i++) { e += (x[i] - y[i]) * (x[i] - y[i]); s += x[i] * x[i]; }
        assertTrue(10 * Math.log10(s / e) > 40);
    }

    @Test public void psolaShiftsPitchAndKeepsLength() {
        float[] x = sine(150, 0.3f, SR * 2);
        VoiceIdentity.Params p = new VoiceIdentity.Params();
        p.pitch = 7; p.formant = 0.9f; p.variation = 0;
        float[] y = VoiceIdentity.process(x, SR, p, Progress.NONE);
        assertEquals(x.length, y.length);
        int zx = 0, zy = 0;
        for (int i = SR / 2; i < SR + SR / 2; i++) {
            if ((x[i - 1] < 0) != (x[i] < 0)) zx++;
            if ((y[i - 1] < 0) != (y[i] < 0)) zy++;
        }
        assertEquals(Math.pow(2, 7 / 12.0), (double) zy / zx, 0.06);
    }

    @Test public void wsolaChangesLengthNotPitch() {
        float[] x = sine(220, 0.3f, SR * 2);
        float[] y = Wsola.stretch(x, SR, 1.25);
        assertEquals(Math.round(x.length / 1.25), y.length);
        int zx = 0, zy = 0;
        for (int i = SR / 4; i < SR; i++) {
            if ((x[i - 1] < 0) != (x[i] < 0)) zx++;
            if ((y[i - 1] < 0) != (y[i] < 0)) zy++;
        }
        assertEquals(1.0, (double) zy / zx, 0.03);
    }

    @Test public void compressorReducesLoudParts() {
        float[] x = new float[SR];
        for (int i = 0; i < SR; i++) x[i] = (float) ((i < SR / 2 ? 0.05 : 0.8) * Math.sin(2 * Math.PI * 300 * i / SR));
        Dynamics.CompParams p = new Dynamics.CompParams();
        p.thresholdDb = -20; p.ratio = 4; p.makeupDb = 0;
        float[] y = BlockFx.runArray(new Dynamics.Compressor(SR, p), x, Progress.NONE);
        double quietIn = Dsp.rms(java.util.Arrays.copyOfRange(x, SR / 8, SR / 2 - 100));
        double quietOut = Dsp.rms(java.util.Arrays.copyOfRange(y, SR / 8, SR / 2 - 100));
        double loudIn = Dsp.rms(java.util.Arrays.copyOfRange(x, SR * 3 / 4, SR));
        double loudOut = Dsp.rms(java.util.Arrays.copyOfRange(y, SR * 3 / 4, SR));
        assertEquals(quietIn, quietOut, quietIn * 0.05);
        assertTrue(loudOut < loudIn * 0.4);
    }

    @Test public void deEsserCutsHissOnly() {
        float[] lo = sine(200, 0.3f, SR), hi = sine(7000, 0.3f, SR), x = new float[SR];
        for (int i = 0; i < SR; i++) x[i] = lo[i] + hi[i];
        float[] y = BlockFx.runArray(new Dynamics.DeEsser(SR, 5000, -30, 10), x, Progress.NONE);
        float[] yl = Biquad.run(y, Biquad.lowShelf(SR, 1, 0));
        double hiOut = Dsp.rms(Biquad.run(java.util.Arrays.copyOfRange(y, SR / 2, SR), Biquad.highpass(SR, 3000, 0.7)));
        double loOut = Dsp.rms(Biquad.run(java.util.Arrays.copyOfRange(y, SR / 2, SR), Biquad.lowShelf(SR, 1000, 0)));
        assertTrue(hiOut < 0.3 / Math.sqrt(2) * 0.5);
        assertTrue(yl.length == SR && loOut > 0.2);
    }

    @Test public void chainKeepsAlignment() {
        float[] x = new float[SR];
        x[10000] = 1f;
        BlockFx c = new Dynamics.Chain(new Dynamics.Gain(0), new Dynamics.Gain(0));
        float[] y = BlockFx.runArray(c, x, Progress.NONE);
        assertEquals(1f, y[10000], 1e-6f);
    }

    private static NoiseReduce.Profile[] one(NoiseReduce.Profile p) { return new NoiseReduce.Profile[]{p}; }

    /** One-second "words" (a buzzing voice) at the given seconds, in a quiet room. */
    private static float[] words(double secs, double... at) {
        java.util.Random r = new java.util.Random(9);
        float[] x = new float[(int) (secs * SR)];
        for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * 0.002);
        for (double w : at) for (int i = 0; i < SR; i++)
            for (int h = 1; h <= 8; h++) x[(int) (w * SR) + i] += (float) (0.15 / h * Math.sin(2 * Math.PI * 130 * h * i / SR));
        return x;
    }

    private static java.util.List<PauseFinder.Span> pauses(float[] x, boolean skipSmall) {
        PauseFinder f = new PauseFinder(SR);
        for (int p = 0; p < x.length; p += 5000) f.add(java.util.Arrays.copyOfRange(x, p, Math.min(x.length, p + 5000)), Math.min(5000, x.length - p));
        return f.find(f.autoThresholdDb(), 0.7, skipSmall);
    }

    @Test public void pausesAreFound() {
        java.util.List<PauseFinder.Span> s = pauses(words(6, 0, 3), true);
        assertEquals(2, s.size());
        assertEquals(SR, s.get(0).start, SR / 20);
        assertEquals(3 * SR, s.get(0).end, SR / 20);
        assertEquals(6 * SR, s.get(1).end);
    }

    @Test public void clicksAndBreathsDoNotSplitAPause() {
        float[] x = words(5, 0, 4);
        java.util.Random r = new java.util.Random(2);
        for (int i = 0; i < SR / 100; i++) x[SR * 3 / 2 + i] += (float) (0.1 * r.nextGaussian());   // click
        for (int i = 0; i < SR * 3 / 10; i++) x[SR * 5 / 2 + i] += (float) (0.012 * r.nextGaussian() * Math.sin(Math.PI * i / (SR * 0.3)));   // breath
        assertTrue(pauses(x, false).size() != 1 || pauses(x, false).get(0).end < 3 * SR);
        java.util.List<PauseFinder.Span> s = pauses(x, true);
        assertEquals(1, s.size());
        assertEquals(SR, s.get(0).start, SR / 20);
        assertEquals(4 * SR, s.get(0).end, SR / 20);
    }

    /** A short quiet word between two pauses must never be taken for a breath. */
    @Test public void quietWordIsKept() {
        float[] x = words(5, 0, 4);
        for (int i = 0; i < SR / 5; i++)
            for (int h = 1; h <= 8; h++) x[SR * 5 / 2 + i] += (float) (0.018 / h * Math.sin(2 * Math.PI * 130 * h * i / SR));
        assertEquals(2, pauses(x, true).size());
    }

    @Test public void cutsLeaveTheWantedLength() {
        java.util.List<long[]> c = PauseFinder.cuts(java.util.Collections.singletonList(new PauseFinder.Span(SR, 3 * SR)), 0.5f, SR);
        assertEquals(1, c.size());
        assertEquals(1.5 * SR, c.get(0)[1] - c.get(0)[0], 2);
        assertTrue(c.get(0)[0] - SR > 3 * SR - c.get(0)[1]);
    }

    @Test public void deReverbKeepsDirectSound() {
        float[] x = new float[SR];
        x[20000] = 1f;
        float[] y = BlockFx.runArray(new DeReverb(SR, 0.6f), x, Progress.NONE);
        int best = 0;
        for (int i = 0; i < y.length; i++) if (Math.abs(y[i]) > Math.abs(y[best])) best = i;
        assertEquals(20000, best);
        assertEquals(1f, y[best], 0.05f);
    }

    @Test public void noisePrintRemovesSteadyNoiseKeepsTone() {
        java.util.Random r = new java.util.Random(7);
        float[] noise = new float[SR * 3];
        for (int i = 0; i < noise.length; i++) noise[i] = (float) (r.nextGaussian() * 0.01);
        NoiseReduce.Profile p = NoiseReduce.learn(java.util.Arrays.copyOf(noise, SR));
        assertEquals(-40f, p.levelDb(), 1.5f);
        float[] x = noise.clone();
        float[] tone = sine(440, 0.3f, SR * 3);
        for (int i = SR * 2; i < SR * 3; i++) x[i] += tone[i];
        float[] y = BlockFx.runArray(NoiseReduce.of(one(p), 15, 0.3f, SR), x, Progress.NONE);
        double nIn = Dsp.rms(java.util.Arrays.copyOfRange(x, SR / 2, SR * 3 / 2));
        double nOut = Dsp.rms(java.util.Arrays.copyOfRange(y, SR / 2, SR * 3 / 2));
        assertTrue(Dsp.gainToDb(nOut / nIn) < -10f);
        double tIn = Dsp.rms(java.util.Arrays.copyOfRange(x, SR * 2 + SR / 4, SR * 3 - SR / 4));
        double tOut = Dsp.rms(java.util.Arrays.copyOfRange(y, SR * 2 + SR / 4, SR * 3 - SR / 4));
        assertEquals(tIn, tOut, tIn * 0.1);
    }

    private static float[] hiss(double secs, double amp, int seed) {
        java.util.Random r = new java.util.Random(seed);
        float[] x = new float[(int) (secs * SR)];
        for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * amp);
        return x;
    }

    private static float change(float[] x, float[] y, double from, double to) {
        return Dsp.gainToDb(Dsp.rms(java.util.Arrays.copyOfRange(y, (int) (from * SR), (int) (to * SR)))
                / Dsp.rms(java.util.Arrays.copyOfRange(x, (int) (from * SR), (int) (to * SR))));
    }

    /** The fan gets 5 dB louder than it was in the sample. */
    @Test public void noisePrintFollowsLouderNoise() {
        float[] x = hiss(6, 0.01, 4);
        for (int i = 3 * SR; i < x.length; i++) x[i] *= 1.78f;
        NoiseReduce.Profile p = NoiseReduce.learn(java.util.Arrays.copyOf(x, SR));
        float[] y = BlockFx.runArray(NoiseReduce.of(one(p), 20, 0.3f, SR), x, Progress.NONE);
        assertTrue(change(x, y, 1, 3) < -17f);
        assertTrue(change(x, y, 4.5, 6) < -17f);
    }

    @Test public void noisePrintSwitchesBetweenSamples() {
        float[] x = hiss(6, 0.02, 5);
        float low = 0;
        for (int i = 0; i < 3 * SR; i++) { low += 0.05f * (x[i] - low); x[i] = low * 3; }   // dull first, bright later
        NoiseReduce.Profile a = NoiseReduce.learn(java.util.Arrays.copyOf(x, SR));
        NoiseReduce.Profile b = NoiseReduce.learn(java.util.Arrays.copyOfRange(x, 5 * SR, 6 * SR));
        float[] y = BlockFx.runArray(NoiseReduce.of(new NoiseReduce.Profile[]{a, b}, 20, 0.3f, SR), x, Progress.NONE);
        assertTrue(change(x, y, 1, 2.8) < -17f);
        assertTrue(change(x, y, 4, 6) < -17f);
    }

    /** Words inside the noise sample are left out, and the user is told. */
    @Test public void noiseSampleIgnoresWords() {
        float[] x = words(4, 2);
        NoiseReduce.Profile clean = NoiseReduce.learn(java.util.Arrays.copyOf(x, 3 * SR / 2));
        NoiseReduce.Profile mixed = NoiseReduce.learn(java.util.Arrays.copyOf(x, 5 * SR / 2));
        assertTrue(clean.dropped < 0.05f);
        assertTrue(mixed.dropped > 0.12f);
        assertEquals(clean.levelDb(), mixed.levelDb(), 2f);
        assertEquals(null, NoiseReduce.learn(new float[SR]));
    }

    @Test public void blendLinesUpBothSides() {
        float[] x = sine(700, 0.2f, SR);
        NoiseReduce.Profile p = NoiseReduce.learn(hiss(1, 1e-5, 1));
        Blend b = new Blend(new Dynamics.Gain(0f), NoiseReduce.of(one(p), 10, 0.3f, SR), 0.5f);
        float[] y = BlockFx.runArray(b, x, Progress.NONE);
        for (int i = SR / 4; i < SR * 3 / 4; i++) assertEquals(x[i], y[i], 2e-3f);
    }

    /** The low harmonics (the "body" of a voice) must come through the noise print untouched. */
    @Test public void noisePrintKeepsVoiceBody() {
        java.util.Random r = new java.util.Random(3);
        int n = SR * 3;
        float[] x = new float[n];
        for (int i = 0; i < n; i++) x[i] = (float) (r.nextGaussian() * 0.02);
        NoiseReduce.Profile p = NoiseReduce.learn(java.util.Arrays.copyOf(x, SR));
        float[] voice = new float[n];
        for (int h = 1; h <= 25; h++)
            for (int i = SR + SR / 2; i < n; i++)
                voice[i] += (float) (0.12 / h * Math.sin(2 * Math.PI * 120 * h * i / SR + h));
        for (int i = 0; i < n; i++) x[i] += voice[i];
        float[] y = BlockFx.runArray(NoiseReduce.of(one(p), 24, 0.3f, SR), x, Progress.NONE);
        for (int h = 1; h <= 3; h++) {
            double in = amp(voice, 120 * h, SR * 2, SR), out = amp(y, 120 * h, SR * 2, SR);
            assertEquals(1.0, out / in, 0.1);
        }
    }

    @Test public void deHumFindsAndRemovesHumKeepsVoice() {
        int n = SR * 6;
        float[] voice = new float[n], x = new float[n];
        java.util.Random r = new java.util.Random(11);
        for (int i = 0; i < n; i++) {
            double tt = (double) i / SR;
            for (int h = 1; h <= 15; h++) voice[i] += (float) (0.08 / h * Math.sin(2 * Math.PI * 137 * h * tt + h));
            voice[i] += (float) (r.nextGaussian() * 0.003);
            double hum = 0;
            for (int h = 1; h <= 5; h++) hum += 0.02 / h * Math.sin(2 * Math.PI * 60.1 * h * tt);
            x[i] = voice[i] + (float) hum;
        }
        DeHum.Hum hum = DeHum.detect(x, SR);
        assertTrue(hum != null);
        assertEquals(60.1, hum.hz, 0.1);
        float[] y = BlockFx.runArray(new DeHum(hum, 30, SR), x, Progress.NONE);
        assertTrue(amp(y, 60.1, SR * 2, SR * 2) < amp(x, 60.1, SR * 2, SR * 2) * 0.1);
        assertEquals(1.0, amp(y, 137, SR * 2, SR * 2) / amp(voice, 137, SR * 2, SR * 2), 0.05);
        assertTrue(DeHum.detect(voice, SR) == null);
    }

    @Test public void deClickRemovesShortClicksOnly() {
        int n = SR * 3;
        float[] clean = new float[n];
        java.util.Random r = new java.util.Random(4);
        for (int i = 0; i < n; i++) clean[i] = (float) (r.nextGaussian() * 0.001);
        // A held vowel-like sound with bright harmonics from 1 s to 2 s.
        for (int i = SR; i < 2 * SR; i++)
            for (int h = 1; h <= 30; h++) clean[i] += (float) (0.1 / h * Math.sin(2 * Math.PI * 150 * h * i / SR));
        float[] x = clean.clone();
        int[] at = {SR / 2, (int) (2.5 * SR)};
        for (int p : at) for (int i = 0; i < 30; i++) x[p + i] += (float) ((i % 2 == 0 ? 0.15 : -0.15) * Math.exp(-i / 8.0));
        float[] y = BlockFx.runArray(new DeClick(SR, 12), x, Progress.NONE);
        for (int p : at) {
            double in = 0, out = 0;
            for (int i = p - 48; i < p + 96; i++) { in += sq(x[i] - clean[i]); out += sq(y[i] - clean[i]); }
            assertTrue(out < in * 0.05);
        }
        double diff = 0, ref = 0;
        for (int i = SR; i < 2 * SR; i++) { diff += sq(y[i] - clean[i]); ref += sq(clean[i]); }
        assertTrue(diff < ref * 1e-4);
    }

    /** A vowel with 120 Hz pitch; `bump` dB extra around 600 Hz makes it throaty. */
    private static float[] vowel(int n, double bump) {
        float[] x = new float[n];
        java.util.Random r = new java.util.Random(8);
        for (int h = 1; h <= 40; h++) {
            double hz = 120 * h, db = -9 * Math.log(Math.max(1, hz / 500)) / Math.log(2) + bump * Math.exp(-sq(Math.log(hz / 600) / 0.35));
            double a = 0.05 * Math.pow(10, db / 20), ph = r.nextDouble() * 6.28;
            for (int i = 0; i < n; i++) x[i] += (float) (a * Math.sin(2 * Math.PI * hz * i / SR + ph));
        }
        return x;
    }

    @Test public void throatSoftenAtZeroChangesNothing() {
        float[] x = vowel(SR * 2, 8);
        float[] y = BlockFx.runArray(new ThroatSoften(SR, ThroatSoften.analyze(x, SR), 0f, true), x, Progress.NONE);
        for (int i = 0; i < x.length; i++) assertEquals(x[i], y[i], 1e-5f);
    }

    @Test public void throatSoftenFindsAndLowersTheThroatBand() {
        float[] x = vowel(SR * 3, 12);
        ThroatSoften.Profile p = ThroatSoften.analyze(x, SR);
        assertTrue("found " + p.throatHz, p.throatHz >= 500 && p.throatHz <= 800);
        float[] y = BlockFx.runArray(ThroatSoften.create(SR, 0.5f, true, x), x, Progress.NONE);
        double throat = 20 * Math.log10(amp(y, 600, SR, SR) / amp(x, 600, SR, SR));
        double low = 20 * Math.log10(amp(y, 120, SR, SR) / amp(x, 120, SR, SR));
        assertTrue("throat " + throat + " low " + low, throat - low < -2 && throat - low > -7);
        // A steady vowel must stay steady: no pumping or roughness added at the pitch rate.
        double lo = 1e9, hi = 0;
        for (int i = SR; i + 2000 < 2 * SR; i += 2000) {
            double e = Dsp.rms(java.util.Arrays.copyOfRange(y, i, i + 2000));
            lo = Math.min(lo, e); hi = Math.max(hi, e);
        }
        assertTrue(hi / lo < 1.03);
    }

    @Test public void throatSoftenRoundsGlottalAttackInsideAWord() {
        // The vowel closes for 40 ms (hamza) and comes back with a push that dies down in 25 ms.
        float[] x = vowel(SR * 2, 4), v = x.clone();
        int at = SR;
        for (int i = at - 1920; i < at; i++) x[i] *= 0.03f;
        for (int i = at; i < at + 4800; i++) x[i] *= (float) (1 + 1.8 * Math.exp(-(i - at) / 1200.0));
        ThroatSoften.Profile p = ThroatSoften.analyze(v, SR);
        float[] off = BlockFx.runArray(new ThroatSoften(SR, p, 0.6f, false), x, Progress.NONE);
        float[] on = BlockFx.runArray(new ThroatSoften(SR, p, 0.6f, true), x, Progress.NONE);
        double push = db(on, at, 800) - db(off, at, 800), after = db(on, at + 9600, 4800) - db(off, at + 9600, 4800);
        assertTrue("push " + push + " after " + after, push < -1.5 && Math.abs(after) < 0.3);
        // Highs of the attack keep their clarity.
        double[] hp = Biquad.highpass(SR, 5000, 0.707);
        double high = db(Biquad.run(on, hp), at, 800) - db(Biquad.run(off, hp), at, 800);
        assertTrue("high " + high, high > -1.5);
    }

    private static double db(float[] x, int from, int len) {
        return Dsp.gainToDb(Dsp.rms(java.util.Arrays.copyOfRange(x, from, from + len)));
    }

    private static double sq(double v) { return v * v; }

    private static double amp(float[] x, double hz, int from, int len) {
        double c = 0, s = 0;
        for (int i = from; i < from + len; i++) {
            double a = 2 * Math.PI * hz * i / SR;
            c += x[i] * Math.cos(a);
            s += x[i] * Math.sin(a);
        }
        return 2 * Math.hypot(c, s) / len;
    }

    /** Singing: rich tone on the given notes (MIDI numbers) with vibrato, 0.6 s each. */
    private static float[] sing(double vibrato, double... midi) {
        int len = SR * 6 / 10;
        float[] x = new float[len * midi.length];
        double ph = 0;
        for (int i = 0; i < x.length; i++) {
            double note = midi[i / len] + vibrato * Math.sin(2 * Math.PI * 5.5 * i / SR);
            ph += 2 * Math.PI * 440 * Math.pow(2, (note - 69) / 12) / SR;
            for (int h = 1; h <= 10; h++) x[i] += (float) (0.15 / h * Math.sin(h * ph + h));
        }
        return x;
    }

    /** Pitch in the middle of note k. */
    private static double sung(float[] x, int k) {
        float[] f = AutoTune.pitch(x, SR);
        double s = 0;
        int n = 0;
        for (int i = k * 120 + 40; i < k * 120 + 80; i++) if (f[i] > 0) { s += 69 + 12 * Math.log(f[i] / 440) / Math.log(2); n++; }
        return s / n;
    }

    private static float[] tune(float[] x, int scale, int root, float strength, float natural) {
        AutoTune.Params p = new AutoTune.Params();
        p.scale = scale; p.root = root; p.strength = strength; p.natural = natural;
        return new AutoTune(SR, p).process(x, 0);
    }

    @Test public void autoTuneMovesWrongNotesToTheScale() {
        float[] y = tune(sing(0.2, 60.3, 61.8, 64.25, 64.7), 1, 0, 1f, 0f);
        double[] want = {60, 62, 64, 65};
        for (int k = 0; k < 4; k++) assertEquals(want[k], sung(y, k), 0.06);
    }

    @Test public void autoTuneKeepsQuarterTonesOfTheMaqam() {
        // Bayati on D: the second note is E half flat. A piano scale would pull it 50 cents away.
        float[] y = tune(sing(0, 62.2, 63.3, 65.2, 62.1), 5, 2, 1f, 0f);
        double[] want = {62, 63.5, 65, 62};
        for (int k = 0; k < 4; k++) assertEquals(want[k], sung(y, k), 0.06);
    }

    @Test public void autoTuneNaturalKeepsVibratoAndLeavesGoodNotesAlone() {
        float[] x = sing(0.3, 60, 62, 64), y = tune(x, 1, 0, 0.85f, 0.7f);
        assertEquals(x.length, y.length);
        float[] a = AutoTune.pitch(x, SR), b = AutoTune.pitch(y, SR);
        for (int k = 0; k < 3; k++) {
            float la = 1e9f, ha = 0, lb = 1e9f, hb = 0;
            for (int i = k * 120 + 30; i < k * 120 + 90; i++) {
                la = Math.min(la, a[i]); ha = Math.max(ha, a[i]);
                lb = Math.min(lb, b[i]); hb = Math.max(hb, b[i]);
            }
            assertTrue((hb / lb - 1) > 0.85 * (ha / la - 1));
        }
        assertEquals(1.0, Dsp.rms(y) / Dsp.rms(x), 0.03);
    }

    @Test public void autoTuneLeavesSilenceAndNoiseAlone() {
        float[] x = new float[SR];
        java.util.Random r = new java.util.Random(5);
        for (int i = SR / 2; i < SR; i++) x[i] = (float) (0.05 * r.nextGaussian());
        float[] y = tune(x, 0, 0, 1f, 0f);
        for (int i = 0; i < SR / 2; i++) assertEquals(0f, y[i], 0f);
        assertEquals(1.0, Dsp.rms(y) / Dsp.rms(x), 0.05);
    }

    @Test public void autoTuneFindsTheMaqam() {
        AutoTune.Found f = AutoTune.detect(sing(0.1, 62, 63.5, 65, 67, 65, 63.5, 62, 60, 62, 67, 69, 70, 69, 67, 65, 63.5, 62), SR);
        assertEquals("بيات", AutoTune.SCALES[f.scale].name);
        assertEquals(2, f.root);
        assertEquals("مي نص بيمول", AutoTune.noteName(350));
    }

    @Test public void echoAndReverbStayStable() {
        float[] x = new float[SR * 4];
        for (int i = 0; i < SR / 2; i++) x[i] = (float) (0.5 * Math.sin(2 * Math.PI * 300 * i / SR));
        float[] e = BlockFx.runArray(new Space.Echo(SR, 400, 0.7f, 0.5f), x, Progress.NONE);
        float[] r = BlockFx.runArray(new Space.Reverb(SR, 1f, 0.5f), x, Progress.NONE);
        assertTrue(Dsp.peak(e) < 1.2f && Dsp.peak(r) < 1.2f);
        // A tail exists after the sound stops, and it decays.
        double t1 = Dsp.rms(java.util.Arrays.copyOfRange(r, SR / 2 + SR / 10, SR));
        double t2 = Dsp.rms(java.util.Arrays.copyOfRange(r, SR * 3, SR * 4));
        assertTrue(t1 > 0.005 && t2 < t1);
        double e1 = Dsp.rms(java.util.Arrays.copyOfRange(e, SR / 2 + SR / 10, SR));
        assertTrue(e1 > 0.01);
    }

    @Test public void metronomeTempoIsDetected() {
        float[] bar = Tempo.metronomeBar(SR, 100, 4);
        float[] x = new float[bar.length * 30];
        for (int i = 0; i < 30; i++) System.arraycopy(bar, 0, x, i * bar.length, bar.length);
        assertEquals(100f, Tempo.estimateBpm(x, SR), 1.5f);
    }

    @Test public void loopTempoChangeIsSeamless() {
        float[] bar = Tempo.metronomeBar(SR, 120, 4);
        float[] loop = new float[bar.length * 4];
        // Start the loop between clicks so the boundary is not on a transient.
        int rot = bar.length / 8;
        for (int i = 0; i < loop.length; i++) loop[i] = bar[(i + rot) % bar.length];
        for (int i = 0; i < loop.length; i++) loop[i] += (float) (0.1 * Math.sin(2 * Math.PI * 110 * i / SR));
        float[] y = Tempo.changeLoop(loop, SR, 1.25, 0, true);
        assertEquals(Math.round(loop.length / 1.25), y.length);
        double avg = 0;
        for (int i = 1; i < y.length; i++) avg += Math.abs(y[i] - y[i - 1]);
        avg /= y.length;
        assertTrue(Math.abs(y[0] - y[y.length - 1]) < avg * 4 + 0.01);
        float[] t2 = new float[y.length * 4];
        for (int i = 0; i < 4; i++) System.arraycopy(y, 0, t2, i * y.length, y.length);
        assertEquals(150f, Tempo.estimateBpm(t2, SR), 3f);
    }
}
