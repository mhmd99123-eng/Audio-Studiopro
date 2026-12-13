package com.mohammed.audiostudio.dsp;

/**
 * Room echo reduction: estimates the late reverberation of every frequency from the energy a
 * moment earlier (exponential decay model by Lebart et al.) and subtracts it spectrally.
 */
public final class DeReverb extends BlockFx {
    private final int n, hop, half, delayFrames;
    private final Fft fft;
    private final float[] win, frame, acc, re, im, gain;
    private final float[][] history;
    private int histPos;
    private final double decay;
    private final float beta, floor;
    private final float[] smoothP;

    /** @param strength 0..1 */
    public DeReverb(int sr, float strength) {
        this(sr, 0.3 + 0.5 * clamp01(strength), 0.6f + 0.6f * clamp01(strength), -8f - 10f * clamp01(strength));
    }

    private static float clamp01(float v) { return Math.max(0f, Math.min(1f, v)); }

    public DeReverb(int sr, double rt60, float beta, float floorDb) {
        this(sr, rt60, beta, floorDb, 1024);
    }

    private DeReverb(int sr, double rt60, float beta, float floorDb, int n) {
        super(n / 4);
        this.n = n;
        hop = n / 4;
        half = n / 2;
        fft = new Fft(n);
        win = new float[n];
        for (int i = 0; i < n; i++) win[i] = (float) Math.sqrt(0.5 - 0.5 * Math.cos(2 * Math.PI * i / n));
        frame = new float[n];
        acc = new float[n];
        re = new float[n];
        im = new float[n];
        gain = new float[half + 1];
        java.util.Arrays.fill(gain, 1f);
        smoothP = new float[half + 1];
        double delta = 3 * Math.log(10) / rt60;
        delayFrames = Math.max(1, Math.round(0.05f * sr / hop));
        decay = Math.exp(-2 * delta * delayFrames * hop / (double) sr);
        this.beta = beta;
        floor = Dsp.dbToGain(floorDb);
        history = new float[delayFrames + 1][half + 1];
    }

    @Override protected int algorithmicLatency() { return n - hop; }

    @Override
    protected void processBlock(float[] in, float[] out) {
        System.arraycopy(frame, hop, frame, 0, n - hop);
        System.arraycopy(in, 0, frame, n - hop, hop);
        for (int i = 0; i < n; i++) { re[i] = frame[i] * win[i]; im[i] = 0f; }
        fft.forward(re, im);

        float[] past = history[(histPos + 1) % history.length]; // power delayFrames ago
        float[] now = history[histPos];
        for (int k = 0; k <= half; k++) {
            float p = re[k] * re[k] + im[k] * im[k];
            smoothP[k] = 0.6f * smoothP[k] + 0.4f * p;
            float late = (float) (decay * past[k]);
            float g = p > 1e-12f ? 1f - beta * late / Math.max(p, 1e-12f) : 1f;
            g = Math.max(floor, Math.min(1f, g));
            gain[k] = g < gain[k] ? 0.5f * gain[k] + 0.5f * g : 0.3f * gain[k] + 0.7f * g;
        }
        System.arraycopy(smoothP, 0, now, 0, half + 1);
        histPos = (histPos + 1) % history.length;

        for (int k = 0; k <= half; k++) { re[k] *= gain[k]; im[k] *= gain[k]; }
        for (int k = 1; k < half; k++) { re[n - k] = re[k]; im[n - k] = -im[k]; }
        im[0] = 0f; im[half] = 0f;
        fft.inverse(re, im);
        for (int i = 0; i < n; i++) acc[i] += re[i] * win[i] * 0.5f;
        System.arraycopy(acc, 0, out, 0, hop);
        System.arraycopy(acc, hop, acc, 0, n - hop);
        java.util.Arrays.fill(acc, n - hop, n, 0f);
    }
}
