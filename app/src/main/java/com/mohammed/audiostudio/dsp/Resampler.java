package com.mohammed.audiostudio.dsp;

/** Windowed-sinc (Kaiser) resampler with a precomputed polyphase table. */
public final class Resampler {
    private static final int HALF_TAPS = 16;
    private static final int PHASES = 256;

    private Resampler() {}

    /** Random access input. */
    public interface Input { float get(int i); int length(); }

    /** Output sink for streaming use. */
    public interface Sink { void write(float[] buf, int n) throws java.io.IOException; }

    public static float[] resample(float[] in, int fromRate, int toRate, Progress progress) {
        if (fromRate == toRate || in.length == 0) return in.clone();
        final float[] src = in;
        int outLen = (int) Math.floor(in.length * ((double) toRate / fromRate));
        final float[] out = new float[outLen];
        final int[] w = {0};
        try {
            resample(new Input() {
                public float get(int i) { return src[i]; }
                public int length() { return src.length; }
            }, fromRate, toRate, (buf, n) -> { System.arraycopy(buf, 0, out, w[0], Math.min(n, outLen - w[0])); w[0] += n; }, progress);
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
        return out;
    }

    /** Streaming resample: reads from in, writes chunks to sink. */
    public static void resample(Input in, int fromRate, int toRate, Sink sink, Progress progress) throws java.io.IOException {
        int inLen = in.length();
        double ratio = (double) toRate / fromRate;
        double cutoff = 0.94 * Math.min(1.0, ratio);
        int taps = 2 * HALF_TAPS;
        // Scale the filter length when down-sampling so the cutoff keeps its sharpness.
        double scale = Math.min(1.0, ratio);
        int half = (int) Math.ceil(HALF_TAPS / scale);
        taps = 2 * half;
        float[][] table = new float[PHASES + 1][taps];
        double beta = 8.0;
        double i0b = besselI0(beta);
        for (int p = 0; p <= PHASES; p++) {
            double frac = (double) p / PHASES;
            for (int t = 0; t < taps; t++) {
                double x = (t - half + 1) - frac; // distance from the output point, in input samples
                double s = cutoff * sinc(cutoff * x);
                double r = x / half;
                double w = Math.abs(r) >= 1 ? 0 : besselI0(beta * Math.sqrt(1 - r * r)) / i0b;
                table[p][t] = (float) (s * w);
            }
        }
        int outLen = (int) Math.floor(inLen * ratio);
        float[] out = new float[8192];
        int fill = 0;
        double step = 1.0 / ratio;
        for (int o = 0; o < outLen; o++) {
            if ((o & 0xFFFF) == 0 && !progress.update((float) o / outLen)) throw new Progress.Cancelled();
            double pos = o * step;
            int base = (int) Math.floor(pos);
            double frac = pos - base;
            int ph = (int) Math.round(frac * PHASES);
            float[] k = table[ph];
            double acc = 0;
            int first = base - half + 1;
            for (int t = 0; t < taps; t++) {
                int idx = first + t;
                if (idx >= 0 && idx < inLen) acc += in.get(idx) * k[t];
            }
            out[fill++] = (float) acc;
            if (fill == out.length) { sink.write(out, fill); fill = 0; }
        }
        if (fill > 0) sink.write(out, fill);
        progress.update(1f);
    }

    private static double sinc(double x) {
        if (Math.abs(x) < 1e-9) return 1.0;
        double a = Math.PI * x;
        return Math.sin(a) / a;
    }

    private static double besselI0(double x) {
        double sum = 1, term = 1, q = x * x / 4;
        for (int k = 1; k < 50; k++) {
            term *= q / (k * k);
            sum += term;
            if (term < 1e-12 * sum) break;
        }
        return sum;
    }
}
