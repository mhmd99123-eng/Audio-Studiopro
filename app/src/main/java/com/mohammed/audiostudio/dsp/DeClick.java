package com.mohammed.audiostudio.dsp;

import java.util.Arrays;

/**
 * Removes mouth clicks (saliva and lip noises): very short sharp sounds, mostly high frequency,
 * that jump far above what is around them. The sound is split into its high part (above about
 * 2.5 kHz) and the rest; only the high part of a click is turned down, back to the level around
 * it, for the few milliseconds the click lasts. Longer sounds (consonants like ت ك س) are left
 * alone because they last longer than a click. Where nothing is found the sound is untouched.
 */
public final class DeClick extends BlockFx {
    private static final int SUB = 24;      // 0.5 ms at 48 kHz
    private static final int W = 40;        // ±20 ms of context
    private static final int MAX_RUN = 10;  // clicks last at most 5 ms
    private static final int REACH = MAX_RUN + 2;
    private static final int QUIET = 16;    // 8 ms before and after must be calm again
    private static final int TAIL = 4;      // the fading end of a click (2 ms) is turned down too

    private static final int TAPS = 193, HALF = TAPS / 2; // linear-phase split, 2 ms long
    private final float[] lp = new float[TAPS];
    private final float[] hist = new float[2 * TAPS];
    private int hp;
    private final float threshold;
    private final int ring = 2 * W + 1;
    private final float[][] xs = new float[ring][SUB], hs = new float[ring][SUB];
    private final float[] e = new float[ring];
    private final float[] sorted = new float[ring];
    private long count;
    private float g = 1f, gPrev = 1f;
    private final float smooth;
    private int fixed;

    /** @param sensitivityDb how far above its surroundings a click must jump (lower = finds more) */
    public DeClick(int sr, float sensitivityDb) {
        super(SUB);
        // Windowed-sinc low-pass at 2.2 kHz (Blackman). high = delayed input − low, so the two
        // parts add back to the input exactly, for sharp sounds too.
        double fc = 2200.0 / sr, sum = 0;
        for (int i = 0; i < TAPS; i++) {
            int m = i - HALF;
            double sinc = m == 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * m) / (Math.PI * m);
            double w = 0.42 - 0.5 * Math.cos(2 * Math.PI * i / (TAPS - 1)) + 0.08 * Math.cos(4 * Math.PI * i / (TAPS - 1));
            lp[i] = (float) (sinc * w);
            sum += lp[i];
        }
        for (int i = 0; i < TAPS; i++) lp[i] /= sum;
        threshold = (float) Math.pow(10, sensitivityDb / 10);
        smooth = (float) Math.exp(-1.0 / (0.0002 * sr));
    }

    /** How many clicks were turned down so far. */
    public int fixedCount() { return fixed; }

    @Override protected int algorithmicLatency() { return W * SUB + HALF; }

    @Override
    protected void processBlock(float[] in, float[] out) {
        int j = (int) (count % ring);
        double sum = 0;
        for (int i = 0; i < SUB; i++) {
            // Two copies of the history so the filter reads one straight run of memory.
            hist[hp] = in[i];
            hist[hp + TAPS] = in[i];
            hp = (hp + 1) % TAPS;
            double low = 0;
            for (int t = 0; t < TAPS; t++) low += lp[t] * hist[hp + t];
            float v = hist[hp + HALF];   // the input, delayed to line up with the filter
            float h = v - (float) low;
            xs[j][i] = v;
            hs[j][i] = h;
            sum += h * h;
        }
        e[j] = (float) (sum / SUB);
        count++;
        if (count <= W) { Arrays.fill(out, 0f); return; }

        // Decide for the sub-block W behind the newest one.
        int c = (int) ((count - 1 - W) % ring);
        System.arraycopy(e, 0, sorted, 0, ring);
        if (count < ring) Arrays.fill(sorted, (int) count, ring, 0f);
        Arrays.sort(sorted);
        int filled = (int) Math.min(count, ring);
        float bg = sorted[ring - filled + filled / 2] + 1e-12f;
        float limit = bg * threshold;

        float target = 1f;
        float peak = clickPeakAround(c, limit, bg);
        if (peak > 0f) {
            // Bring the click's high part down to the level around it.
            target = (float) Math.min(1.0, Math.sqrt(bg / peak));
            if (target < 0.9f && gPrev >= 0.9f) fixed++;
        }
        gPrev = target;
        float[] x = xs[c], h = hs[c];
        for (int i = 0; i < SUB; i++) {
            // Fast but smooth gain changes (0.2 ms) so the repair itself makes no click.
            g = target + (g - target) * smooth;
            out[i] = x[i] - h[i] * (1f - g);
        }
    }

    private int idx(int k) { return ((k % ring) + ring) % ring; }

    /**
     * If sub-block c lies in (or just around) a short loud burst with calm sound before and after
     * it, returns the burst's peak energy, else 0. Longer sounds and steady loud parts are not
     * clicks.
     */
    private float clickPeakAround(int c, float limit, float bg) {
        for (int d = -3; d <= 1; d++) {
            int k = c + d;
            if (e[idx(k)] <= limit) continue;
            int start = k, end = k;
            while (end - start < REACH && end + 1 <= c + W - QUIET - TAIL && e[idx(end + 1)] > limit) end++;
            while (end - start < REACH && start - 1 >= c - W + QUIET && e[idx(start - 1)] > limit) start--;
            if (end - start + 1 > MAX_RUN) return 0f;
            if (c < start - 1 || c > end + TAIL) continue;
            // Calm around it: in voiced speech the high part pulses with every vocal-cord beat, so
            // a burst that has loud neighbours within 8 ms is the voice, not a click.
            double before = 0, after = 0, near = 0;
            for (int q = 1; q <= QUIET; q++) {
                float b = e[idx(start - 1 - q)], a = e[idx(end + TAIL + q)];
                before += b; after += a; near = Math.max(near, Math.max(a, b));
            }
            if (near > bg * 6 || before / QUIET > bg * 2.5 || after / QUIET > bg * 2.5) return 0f;
            float peak = 0f;
            for (int q = start; q <= end; q++) peak = Math.max(peak, e[idx(q)]);
            return peak;
        }
        return 0f;
    }
}
