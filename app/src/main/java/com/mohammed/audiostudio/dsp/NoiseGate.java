package com.mohammed.audiostudio.dsp;

import java.util.Arrays;

/** Look-ahead noise gate with hysteresis, hold and smooth gain ramps (streaming). */
public final class NoiseGate extends BlockFx {

    public static final class Params {
        /** Level (dBFS RMS) above which the gate opens. */
        public float thresholdDb = -45f;
        /** How much quieter the closed gate makes the audio, in dB (negative). */
        public float reductionDb = -30f;
        public float attackMs = 3f;
        public float holdMs = 120f;
        public float releaseMs = 150f;
        public float lookaheadMs = 6f;
    }

    private final int look, win, hold;
    private final float openThr, closeThr, floor, atk, rel;
    private final float[] delay, sq;
    private int dPos, sqPos, holdLeft;
    private double sum;
    private boolean open;
    private float g;

    public NoiseGate(int sr, Params p) {
        super(256);
        look = Math.max(1, Math.round(sr * p.lookaheadMs / 1000f));
        win = Math.max(1, Math.round(sr * 0.005f));
        hold = Math.round(sr * p.holdMs / 1000f);
        openThr = Dsp.dbToGain(p.thresholdDb);
        closeThr = Dsp.dbToGain(p.thresholdDb - 4f);
        floor = Dsp.dbToGain(Math.min(0f, p.reductionDb));
        atk = coef(p.attackMs, sr);
        rel = coef(p.releaseMs, sr);
        delay = new float[look];
        sq = new float[win];
        g = floor;
    }

    @Override
    protected int algorithmicLatency() { return look; }

    @Override
    protected void processBlock(float[] in, float[] out) {
        for (int i = 0; i < block; i++) {
            float x = in[i];
            float s2 = x * x;
            sum += s2 - sq[sqPos];
            sq[sqPos] = s2;
            if (++sqPos == win) sqPos = 0;
            if (sum < 0) sum = 0;
            float level = (float) Math.sqrt(sum / win);

            if (level >= openThr) { open = true; holdLeft = hold; }
            else if (open && level < closeThr) {
                if (holdLeft > 0) holdLeft--; else open = false;
            }
            float target = open ? 1f : floor;
            g += (target - g) * (target > g ? atk : rel);

            float delayed = delay[dPos];
            delay[dPos] = x;
            if (++dPos == look) dPos = 0;
            out[i] = delayed * g;
        }
    }

    public static float[] process(float[] x, int sr, Params p, Progress progress) {
        return runArray(new NoiseGate(sr, p), x, progress);
    }

    /** Suggest a threshold a few dB above the measured noise floor. */
    public static float estimateThresholdDb(float[] x, int sr) {
        int w = Math.max(1, sr / 50); // 20 ms
        int frames = x.length / w;
        if (frames < 5) return -45f;
        float[] lv = new float[frames];
        for (int f = 0; f < frames; f++) {
            double s = 0;
            for (int i = f * w; i < (f + 1) * w; i++) s += (double) x[i] * x[i];
            lv[f] = Dsp.gainToDb(Math.sqrt(s / w));
        }
        Arrays.sort(lv);
        float noise = lv[Math.max(0, frames / 10)];
        float speech = lv[Math.min(frames - 1, frames * 9 / 10)];
        float thr = Math.min(noise + 8f, speech - 12f);
        return Math.max(-75f, Math.min(-20f, thr));
    }

    private static float coef(float ms, int sr) {
        float samples = Math.max(1f, ms * sr / 1000f);
        return (float) (1 - Math.exp(-1.0 / samples));
    }
}
