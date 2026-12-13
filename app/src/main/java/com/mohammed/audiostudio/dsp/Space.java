package com.mohammed.audiostudio.dsp;

/** Creative space effects: echo (delay) and reverb (Freeverb-style). */
public final class Space {
    private Space() {}

    /** Repeating echo with a darker sound on every repeat. */
    public static final class Echo extends BlockFx {
        private final float[] line;
        private final float fb, wet, dry;
        private final float damp;
        private int pos;
        private float lp;

        public Echo(int sr, float delayMs, float feedback, float mix) {
            super(256);
            line = new float[Math.max(1, Math.round(sr * delayMs / 1000f))];
            fb = Math.max(0f, Math.min(0.9f, feedback));
            wet = Math.max(0f, Math.min(1f, mix));
            dry = 1f - wet * 0.5f;
            damp = 0.35f;
        }

        @Override protected int algorithmicLatency() { return 0; }

        @Override
        protected void processBlock(float[] in, float[] out) {
            for (int i = 0; i < block; i++) {
                float d = line[pos];
                lp = lp + (d - lp) * (1f - damp);
                line[pos] = in[i] + lp * fb;
                if (++pos == line.length) pos = 0;
                out[i] = in[i] * dry + d * wet;
            }
        }
    }

    /** Freeverb-style reverb (8 combs + 4 all-passes), mono. */
    public static final class Reverb extends BlockFx {
        private static final int[] COMB = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
        private static final int[] ALL = {556, 441, 341, 225};
        private final float[][] comb = new float[8][], all = new float[4][];
        private final int[] ci = new int[8], ai = new int[4];
        private final float[] store = new float[8];
        private final float room, damp, wet, dry;
        private final float[] pre;
        private int prePos;

        /**
         * @param size 0..1 (small room .. large hall)
         * @param mix  0..1 wet amount
         */
        public Reverb(int sr, float size, float mix) {
            super(256);
            float scale = sr / 44100f;
            for (int i = 0; i < 8; i++) comb[i] = new float[Math.max(1, Math.round(COMB[i] * scale))];
            for (int i = 0; i < 4; i++) all[i] = new float[Math.max(1, Math.round(ALL[i] * scale))];
            float s = Math.max(0f, Math.min(1f, size));
            room = 0.7f + 0.28f * s;
            damp = 0.45f - 0.2f * s;
            wet = Math.max(0f, Math.min(1f, mix));
            dry = 1f - wet * 0.4f;
            pre = new float[Math.max(1, Math.round(sr * (0.005f + 0.03f * s)))];
        }

        @Override protected int algorithmicLatency() { return 0; }

        @Override
        protected void processBlock(float[] in, float[] out) {
            for (int i = 0; i < block; i++) {
                float x = in[i];
                float delayed = pre[prePos];
                pre[prePos] = x;
                if (++prePos == pre.length) prePos = 0;
                float inp = delayed * 0.015f;
                float acc = 0f;
                for (int c = 0; c < 8; c++) {
                    float[] buf = comb[c];
                    float o = buf[ci[c]];
                    store[c] = o * (1 - damp) + store[c] * damp;
                    buf[ci[c]] = inp + store[c] * room;
                    if (++ci[c] == buf.length) ci[c] = 0;
                    acc += o;
                }
                for (int a = 0; a < 4; a++) {
                    float[] buf = all[a];
                    float bo = buf[ai[a]];
                    float o = -acc + bo;
                    buf[ai[a]] = acc + bo * 0.5f;
                    if (++ai[a] == buf.length) ai[a] = 0;
                    acc = o;
                }
                out[i] = x * dry + acc * wet * 3f;
            }
        }
    }
}
