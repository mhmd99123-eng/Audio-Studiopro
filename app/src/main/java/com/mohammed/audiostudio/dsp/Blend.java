package com.mohammed.audiostudio.dsp;

/**
 * Two effects side by side on the same sound, mixed together. The faster one is delayed so both
 * line up exactly. Used for "sample + AI" noise removal: running one after the other makes the AI
 * work on an already filtered voice, which costs clarity; side by side keeps the best of both.
 */
public final class Blend extends BlockFx implements AutoCloseable {
    private static final int BLOCK = 256;
    private final BlockFx a, b;
    private final float share;
    private final int lat;
    private final float[] ringA, ringB, outA = new float[BLOCK], outB = new float[BLOCK];
    private int atA, atB;

    /** @param share how much of the result comes from a (0..1); the rest comes from b */
    public Blend(BlockFx a, BlockFx b, float share) {
        super(BLOCK);
        this.a = a;
        this.b = b;
        this.share = Math.max(0f, Math.min(1f, share));
        lat = Math.max(a.latency(), b.latency());
        ringA = new float[lat - a.latency()];
        ringB = new float[lat - b.latency()];
    }

    @Override protected int algorithmicLatency() { return lat; }

    @Override
    protected void processBlock(float[] in, float[] out) {
        a.process(in, 0, outA, 0, block);
        b.process(in, 0, outB, 0, block);
        atA = delay(outA, ringA, atA);
        atB = delay(outB, ringB, atB);
        for (int i = 0; i < block; i++) out[i] = share * outA[i] + (1f - share) * outB[i];
    }

    private static int delay(float[] x, float[] ring, int at) {
        if (ring.length == 0) return 0;
        for (int i = 0; i < x.length; i++) {
            float old = ring[at];
            ring[at] = x[i];
            x[i] = old;
            if (++at == ring.length) at = 0;
        }
        return at;
    }

    @Override
    public void close() {
        for (BlockFx f : new BlockFx[]{a, b})
            if (f instanceof AutoCloseable) try { ((AutoCloseable) f).close(); } catch (Exception ignored) { }
    }
}
