package com.mohammed.audiostudio.dsp;

/** Tools for musicians: tempo detection, tempo/key change of loops, metronome. */
public final class Tempo {
    private Tempo() {}

    /** Estimated tempo in BPM (60..180), or 0 when there is no clear beat. */
    public static float estimateBpm(float[] x, int sr) {
        int h = sr / 200; // 5 ms
        int n = Math.min(x.length / h, 200 * 60); // first minute is enough
        if (n < 400) return 0f;
        double[] o = new double[n];
        double prev = 0, mean = 0;
        for (int f = 0; f < n; f++) {
            double e = 0;
            for (int i = f * h; i < (f + 1) * h; i++) e += x[i] * x[i];
            double l = Math.log(Math.sqrt(e / h) + 1e-6);
            o[f] = Math.max(0, l - prev);
            prev = l;
            mean += o[f];
        }
        mean /= n;
        for (int f = 0; f < n; f++) o[f] -= mean;
        int lo = (int) Math.round(60.0 / 180 * 200), hi = (int) Math.round(60.0 / 60 * 200);
        double best = 0;
        int bestLag = 0;
        double[] ac = new double[hi + 2];
        for (int lag = lo - 1; lag <= hi + 1; lag++) {
            double s = 0;
            for (int f = 0; f + lag < n; f++) s += o[f] * o[f + lag];
            ac[Math.min(hi + 1, lag)] = s;
        }
        for (int lag = lo; lag <= hi; lag++) {
            // Favour lags whose double also matches (bar structure) to avoid half/double errors.
            double s = ac[lag] + (2 * lag <= hi + 1 ? 0.5 * ac[Math.min(hi + 1, 2 * lag)] : 0);
            if (s > best) { best = s; bestLag = lag; }
        }
        if (bestLag == 0 || best <= 0) return 0f;
        // Parabolic refinement.
        double a = ac[bestLag - 1], b = ac[bestLag], c = ac[bestLag + 1];
        double den = a - 2 * b + c;
        double shift = Math.abs(den) > 1e-12 ? 0.5 * (a - c) / den : 0;
        double lag = bestLag + Math.max(-1, Math.min(1, shift));
        return (float) (60.0 * 200 / lag);
    }

    /**
     * Change the tempo and the key of a loop, keeping it seamless: the loop is processed with
     * its own end in front and its own start behind, then the middle is kept.
     * @param tempo 1.1 = 10% faster
     * @param semis key change in semitones
     */
    public static float[] changeLoop(float[] loop, int sr, double tempo, double semis, boolean circular) {
        if (Math.abs(tempo - 1) < 1e-4 && Math.abs(semis) < 1e-3) return loop.clone();
        int len = loop.length;
        int pad = circular ? Math.min(len, sr / 2) : 0;
        float[] x = new float[len + 2 * pad];
        for (int i = 0; i < pad; i++) x[i] = loop[len - pad + i];
        System.arraycopy(loop, 0, x, pad, len);
        for (int i = 0; i < pad; i++) x[pad + len + i] = loop[i];
        double r = Math.pow(2, semis / 12.0);
        // Stretch by r/tempo with WSOLA, then resample by r: length / tempo, pitch * r.
        float[] stretched = Wsola.stretch(x, sr, tempo / r);
        float[] y = Math.abs(r - 1) < 1e-4 ? stretched
                : Resampler.resample(stretched, sr, (int) Math.round(sr / r), Progress.NONE);
        int outLen = (int) Math.round(len / tempo);
        int start = (int) Math.round(pad / tempo);
        float[] out = new float[outLen];
        for (int i = 0; i < outLen; i++) {
            int k = start + i;
            out[i] = k < y.length ? y[k] : 0f;
        }
        if (circular) {
            // The audio right after the end continues into the loop start: blend it in so the
            // jump from the last sample back to the first is seamless.
            int xf = Math.min(outLen / 4, sr / 50);
            for (int i = 0; i < xf; i++) {
                int k = start + outLen + i;
                float after = k < y.length ? y[k] : out[i];
                float f = (i + 0.5f) / xf;
                out[i] = out[i] * f + after * (1 - f);
            }
        }
        return out;
    }

    /** One bar of metronome clicks; the first beat is higher (accent). */
    public static float[] metronomeBar(int sr, float bpm, int beats) {
        int beat = Math.max(1, Math.round(sr * 60f / Math.max(20f, bpm)));
        float[] out = new float[beat * Math.max(1, beats)];
        int click = Math.min(beat, sr * 30 / 1000);
        for (int b = 0; b < beats; b++) {
            boolean accent = b == 0;
            double f = accent ? 2000 : 1300;
            float amp = accent ? 0.7f : 0.45f;
            for (int i = 0; i < click; i++) {
                double env = Math.exp(-i / (sr * 0.006));
                out[b * beat + i] = (float) (amp * env * Math.sin(2 * Math.PI * f * i / sr));
            }
        }
        return out;
    }
}
