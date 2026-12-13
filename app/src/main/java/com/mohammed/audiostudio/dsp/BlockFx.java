package com.mohammed.audiostudio.dsp;

/**
 * Streaming effect that works on fixed blocks but accepts any number of samples per call.
 * Output sample j corresponds to input sample j - latency(), so long files can be processed
 * chunk by chunk with constant memory.
 */
public abstract class BlockFx {
    protected final int block;
    private final float[] inBuf;
    private float[] cur, next;
    private int inCount, pos;

    protected BlockFx(int block) {
        this.block = block;
        inBuf = new float[block];
        cur = new float[block];
        next = new float[block];
    }

    /** Process one full block. Write exactly block samples to out. */
    protected abstract void processBlock(float[] in, float[] out);

    /** Delay inside processBlock, in samples. */
    protected abstract int algorithmicLatency();

    public final int latency() { return block + algorithmicLatency(); }

    public final void process(float[] in, int inOff, float[] out, int outOff, int n) {
        for (int i = 0; i < n; i++) {
            out[outOff + i] = cur[pos];
            inBuf[inCount++] = in == null ? 0f : in[inOff + i];
            pos++;
            if (inCount == block) {
                processBlock(inBuf, next);
                inCount = 0;
            }
            if (pos == block) {
                float[] t = cur; cur = next; next = t;
                pos = 0;
            }
        }
    }

    /** Run over a whole array and return the time-aligned result (same length). */
    public static float[] runArray(BlockFx fx, float[] in, Progress progress) {
        int lat = fx.latency();
        float[] out = new float[in.length];
        int chunk = 8192;
        float[] tmp = new float[chunk];
        long total = (long) in.length + lat;
        long fed = 0;
        int written = 0;
        while (fed < total) {
            int n = (int) Math.min(chunk, total - fed);
            int avail = (int) Math.max(0, Math.min(n, in.length - fed));
            float[] src = tmp;
            if (avail > 0) System.arraycopy(in, (int) fed, src, 0, avail);
            for (int i = avail; i < n; i++) src[i] = 0f;
            float[] o = new float[n];
            fx.process(src, 0, o, 0, n);
            for (int i = 0; i < n; i++) {
                long idx = fed + i - lat;
                if (idx >= 0 && idx < out.length) out[(int) idx] = o[i];
            }
            fed += n;
            written += n;
            if (!progress.update((float) fed / total)) throw new Progress.Cancelled();
        }
        return out;
    }
}
