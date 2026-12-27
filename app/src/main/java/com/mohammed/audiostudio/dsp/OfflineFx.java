package com.mohammed.audiostudio.dsp;

/**
 * Effect that processes a whole chunk at once. Output length is input length * ratio().
 * Long audio is cut into chunks at quiet points by FxRunner.
 */
public interface OfflineFx {
    /** @param startSec timeline time of in[0], so slow modulations continue across chunks */
    float[] process(float[] in, double startSec);

    double ratio();

    /** How far around every 10 seconds a quiet point to cut at may be. */
    default double searchSec() { return 2; }

    /** Tempo change: faster or slower, with or without keeping the pitch. */
    static OfflineFx tempo(int sr, double tempo, boolean keepPitch) {
        return new OfflineFx() {
            @Override public float[] process(float[] in, double startSec) {
                if (keepPitch) return Wsola.stretch(in, sr, tempo);
                int target = (int) Math.round(in.length / tempo);
                float[] y = Resampler.resample(in, sr, (int) Math.round(sr / tempo), Progress.NONE);
                if (y.length == target) return y;
                float[] r = new float[target];
                System.arraycopy(y, 0, r, 0, Math.min(target, y.length));
                return r;
            }

            @Override public double ratio() { return 1.0 / tempo; }
        };
    }
}
