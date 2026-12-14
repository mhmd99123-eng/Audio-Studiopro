package com.mohammed.audiostudio.dsp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Removes electrical hum (50 or 60 Hz and its harmonics, the buzz from chargers and power lines).
 * The hum is found automatically from a fine spectrum of the recording, then each harmonic that
 * stands out is cut with a very narrow notch (a few Hz wide), so the voice next to it stays.
 */
public final class DeHum extends BlockFx {
    private static final int FFT = 1 << 16;
    private static final double WIDTH_HZ = 4;

    /** What was found: the exact hum frequency and which harmonics (1 = the hum itself) are there. */
    public static final class Hum {
        public final double hz;
        public final int[] harmonics;

        Hum(double hz, int[] harmonics) { this.hz = hz; this.harmonics = harmonics; }
    }

    /** Look for hum in x. Returns null when there is none worth removing. */
    public static Hum detect(float[] x, int sr) {
        if (x.length < FFT) {
            if (x.length < sr) return null;
            x = Arrays.copyOf(x, FFT); // pad, still enough resolution
        }
        Fft fft = new Fft(FFT);
        float[] re = new float[FFT], im = new float[FFT];
        double[] pow = new double[FFT / 2 + 1];
        int hop = FFT / 2, frames = 0;
        for (int start = 0; start + FFT <= x.length && frames < 24; start += hop, frames++) {
            for (int i = 0; i < FFT; i++) {
                re[i] = (float) (x[start + i] * (0.5 - 0.5 * Math.cos(2 * Math.PI * i / FFT)));
                im[i] = 0f;
            }
            fft.forward(re, im);
            for (int k = 0; k < pow.length; k++) pow[k] += (double) re[k] * re[k] + (double) im[k] * im[k];
        }
        double binHz = (double) sr / FFT;
        Hum best = null;
        double bestScore = 0;
        for (double base : new double[]{50, 60}) {
            List<Integer> found = new ArrayList<>();
            double score = 0, fSum = 0, wSum = 0;
            for (int h = 1; h * base < Math.min(4000, sr / 2.0 - 50); h++) {
                double centre = h * base;
                int lo = (int) Math.floor(centre * 0.985 / binHz), hi = (int) Math.ceil(centre * 1.015 / binHz);
                int peak = lo;
                for (int k = lo; k <= hi; k++) if (pow[k] > pow[peak]) peak = k;
                // Background: median of the bins around (±10 Hz), leaving out the peak itself.
                int span = (int) Math.round(10 / binHz), guard = (int) Math.round(2 / binHz);
                double[] around = new double[2 * span];
                int n = 0;
                for (int k = peak - span; k <= peak + span; k++)
                    if (Math.abs(k - peak) > guard && k > 0 && k < pow.length) around[n++] = pow[k];
                if (n == 0) continue;
                Arrays.sort(around, 0, n);
                double ratio = pow[peak] / (around[n / 2] + 1e-30);
                if (ratio < 8) continue; // 9 dB above its surroundings
                found.add(h);
                double w = Math.log(ratio);
                score += w;
                // Parabolic interpolation for the exact frequency.
                double a = pow[peak - 1], b = pow[peak], c = pow[peak + 1];
                double d = (a - 2 * b + c) == 0 ? 0 : 0.5 * (a - c) / (a - 2 * b + c);
                fSum += w * ((peak + d) * binHz / h);
                wSum += w;
            }
            if (found.isEmpty() || score <= bestScore) continue;
            // The hum itself or at least two harmonics must be there.
            if (!found.contains(1) && found.size() < 2) continue;
            // Cut every harmonic up to the highest one found: the ones in between are usually
            // there too, just hidden under the voice, and a 4 Hz notch costs the voice nothing.
            int top = found.get(found.size() - 1);
            int[] hs = new int[top];
            for (int i = 0; i < top; i++) hs[i] = i + 1;
            bestScore = score;
            best = new Hum(fSum / wSum, hs);
        }
        return best;
    }

    private final Biquad.State[] notches;

    /** @param depthDb how deep each notch cuts (e.g. 30) */
    public DeHum(Hum hum, float depthDb, int sr) {
        super(256);
        notches = new Biquad.State[hum.harmonics.length];
        for (int i = 0; i < notches.length; i++) {
            double f = hum.hz * hum.harmonics[i];
            notches[i] = new Biquad.State(Biquad.peaking(sr, f, f / WIDTH_HZ, -Math.abs(depthDb)));
        }
    }

    @Override protected int algorithmicLatency() { return 0; }

    @Override
    protected void processBlock(float[] in, float[] out) {
        for (int i = 0; i < block; i++) {
            float v = in[i];
            for (Biquad.State s : notches) v = s.step(v);
            out[i] = v;
        }
    }
}
