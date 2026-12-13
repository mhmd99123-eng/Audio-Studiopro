package com.mohammed.audiostudio.dsp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Compressor, de-esser, equaliser, gain and the "broadcast voice" chain, all streaming. */
public final class Dynamics {
    private Dynamics() {}

    // ------------------------------------------------------------------ compressor

    public static final class CompParams {
        public float thresholdDb = -24f;
        public float ratio = 3f;
        public float attackMs = 5f;
        public float releaseMs = 120f;
        public float kneeDb = 6f;
        /** Gain after compression; NaN = automatic. */
        public float makeupDb = Float.NaN;
    }

    /** Feed-forward RMS compressor with a soft knee. */
    public static final class Compressor extends BlockFx {
        private final float thr, ratio, knee, makeup;
        private final double det, atk, rel;
        private double env = 1e-10, grDb;

        public Compressor(int sr, CompParams p) {
            super(256);
            thr = p.thresholdDb;
            ratio = Math.max(1f, p.ratio);
            knee = Math.max(0f, p.kneeDb);
            makeup = Dsp.dbToGain(Float.isNaN(p.makeupDb) ? autoMakeup(p) : p.makeupDb);
            det = Math.exp(-1.0 / (sr * 0.005));
            atk = Math.exp(-1.0 / (sr * Math.max(0.1f, p.attackMs) / 1000.0));
            rel = Math.exp(-1.0 / (sr * Math.max(1f, p.releaseMs) / 1000.0));
        }

        /** Half of the reduction a 0 dBFS-ish voice peak would get. */
        static float autoMakeup(CompParams p) {
            float over = Math.max(0f, -12f - p.thresholdDb);
            return Math.min(12f, over * (1f - 1f / Math.max(1f, p.ratio)) * 0.6f);
        }

        @Override protected int algorithmicLatency() { return 0; }

        @Override
        protected void processBlock(float[] in, float[] out) {
            for (int i = 0; i < block; i++) {
                float x = in[i];
                env = det * env + (1 - det) * x * x;
                double lev = 10 * Math.log10(env + 1e-12);
                double target = gainReduction(lev);
                grDb = target > grDb ? atk * grDb + (1 - atk) * target : rel * grDb + (1 - rel) * target;
                out[i] = (float) (x * Math.pow(10, -grDb / 20) * makeup);
            }
        }

        private double gainReduction(double lev) {
            double over = lev - thr;
            if (knee > 0 && Math.abs(over) <= knee / 2) {
                double t = over + knee / 2;
                return (1 - 1 / ratio) * t * t / (2 * knee);
            }
            return over > 0 ? over * (1 - 1 / ratio) : 0;
        }
    }

    // ------------------------------------------------------------------ de-esser

    /** Turns down the highs (dynamic high shelf) only while sibilants are loud. */
    public static final class DeEsser extends BlockFx {
        private final int sr;
        private final float freq;
        private final Biquad.State hp;
        private final float thrDb, maxRed;
        private final double det, atk, rel;
        private double env = 1e-10, grDb;
        private double[] shelf;
        private double x1, x2, y1, y2;
        private float lastGr = -1f;

        public DeEsser(int sr, float freq, float thresholdDb, float maxReductionDb) {
            super(256);
            this.sr = sr;
            this.freq = freq;
            hp = new Biquad.State(Biquad.highpass(sr, freq, 0.707));
            thrDb = thresholdDb;
            maxRed = maxReductionDb;
            det = Math.exp(-1.0 / (sr * 0.003));
            atk = Math.exp(-1.0 / (sr * 0.001));
            rel = Math.exp(-1.0 / (sr * 0.05));
            shelf = Biquad.highShelf(sr, freq * 0.8, 0);
        }

        @Override protected int algorithmicLatency() { return 0; }

        @Override
        protected void processBlock(float[] in, float[] out) {
            for (int i = 0; i < block; i++) {
                float x = in[i];
                float h = hp.step(x);
                env = det * env + (1 - det) * h * h;
                double lev = 10 * Math.log10(env + 1e-12);
                double target = Math.min(maxRed, Math.max(0, (lev - thrDb) * 0.75));
                grDb = target > grDb ? atk * grDb + (1 - atk) * target : rel * grDb + (1 - rel) * target;
                if ((i & 15) == 0) {
                    float q = (float) (Math.round(grDb * 4) / 4.0);
                    if (q != lastGr) { shelf = Biquad.highShelf(sr, freq * 0.8, -q); lastGr = q; }
                }
                double[] k = shelf;
                double o = k[0] * x + k[1] * x1 + k[2] * x2 - k[3] * y1 - k[4] * y2;
                x2 = x1; x1 = x; y2 = y1; y1 = o;
                out[i] = (float) o;
            }
        }

        /** Level of the loudest sibilant moments (dB), measured on a sample of the voice. */
        public static float suggestThreshold(float[] x, int sr, float freq) {
            float[] h = Biquad.run(x, Biquad.highpass(sr, freq, 0.707));
            int w = sr / 100;
            int frames = x.length / w;
            if (frames < 10) return -30f;
            float[] full = new float[frames], hi = new float[frames];
            float maxFull = -120f;
            for (int f = 0; f < frames; f++) {
                double a = 0, b = 0;
                for (int i = f * w; i < (f + 1) * w; i++) { a += x[i] * x[i]; b += h[i] * h[i]; }
                full[f] = Dsp.gainToDb(Math.sqrt(a / w));
                hi[f] = Dsp.gainToDb(Math.sqrt(b / w));
                maxFull = Math.max(maxFull, full[f]);
            }
            List<Float> active = new ArrayList<>();
            for (int f = 0; f < frames; f++) if (full[f] > maxFull - 40) active.add(hi[f]);
            if (active.isEmpty()) return -30f;
            float[] s = new float[active.size()];
            for (int i = 0; i < s.length; i++) s[i] = active.get(i);
            Arrays.sort(s);
            return s[(int) (s.length * 0.85)];
        }
    }

    // ------------------------------------------------------------------ equaliser and gain

    public static final class EqParams {
        public boolean lowCut = true;
        public float bassDb, midDb, trebleDb;
    }

    public static final class Eq extends BlockFx {
        private final List<Biquad.State> chain = new ArrayList<>();

        public Eq(int sr, EqParams p) {
            super(256);
            if (p.lowCut) chain.add(new Biquad.State(Biquad.highpass(sr, 80, 0.707)));
            if (Math.abs(p.bassDb) > 0.05f) chain.add(new Biquad.State(Biquad.lowShelf(sr, 150, p.bassDb)));
            if (Math.abs(p.midDb) > 0.05f) chain.add(new Biquad.State(Biquad.peaking(sr, 1500, 0.9, p.midDb)));
            if (Math.abs(p.trebleDb) > 0.05f) chain.add(new Biquad.State(Biquad.highShelf(sr, 6000, p.trebleDb)));
        }

        @Override protected int algorithmicLatency() { return 0; }

        @Override
        protected void processBlock(float[] in, float[] out) {
            for (int i = 0; i < block; i++) {
                float v = in[i];
                for (Biquad.State s : chain) v = s.step(v);
                out[i] = v;
            }
        }
    }

    public static final class Gain extends BlockFx {
        private final float g;

        public Gain(float db) { super(256); g = Dsp.dbToGain(db); }

        @Override protected int algorithmicLatency() { return 0; }

        @Override
        protected void processBlock(float[] in, float[] out) {
            for (int i = 0; i < block; i++) out[i] = in[i] * g;
        }
    }

    /** Several effects in a row. */
    public static final class Chain extends BlockFx {
        private final BlockFx[] fx;
        private final int lat;
        private float[] tmp = new float[256];

        public Chain(BlockFx... fx) {
            super(256);
            this.fx = fx;
            int l = 0;
            for (BlockFx f : fx) l += f.latency();
            lat = l;
        }

        @Override protected int algorithmicLatency() { return lat; }

        @Override
        protected void processBlock(float[] in, float[] out) {
            System.arraycopy(in, 0, out, 0, block);
            for (BlockFx f : fx) {
                f.process(out, 0, tmp, 0, block);
                System.arraycopy(tmp, 0, out, 0, block);
            }
        }
    }

    /**
     * "Broadcast voice": low cut, gentle compression and a little presence. The level after
     * processing is matched to the input (measured on the sample), so it does not get quieter.
     * @param amount 0..1
     * @param sample a few seconds of the voice
     */
    public static BlockFx broadcast(int sr, float amount, float[] sample) {
        float speechDb = speechLevel(sample, sr);
        float makeup = matchMakeup(sr, sample, () -> broadcastChain(sr, amount, speechDb, 0f));
        return broadcastChain(sr, amount, speechDb, makeup);
    }

    private static BlockFx broadcastChain(int sr, float amount, float speechDb, float makeupDb) {
        EqParams eq = new EqParams();
        eq.lowCut = true;
        eq.bassDb = -1f * amount;
        CompParams c = new CompParams();
        c.thresholdDb = speechDb - 2f - 8f * amount;
        c.ratio = 2f + 2.5f * amount;
        c.attackMs = 6f;
        c.releaseMs = 140f;
        c.makeupDb = makeupDb;
        return new Chain(new Eq(sr, eq), new Compressor(sr, c), new Presence(sr, 2.5f * amount));
    }

    /** Makeup gain (dB) that brings the processed sample back to the loudness of the original. */
    public static float matchMakeup(int sr, float[] sample, java.util.function.Supplier<BlockFx> fx) {
        if (sample.length < sr / 2) return 0f;
        float before = Loudness.integrated(sample, sr);
        if (before <= -69f) return 0f;
        float after = Loudness.integrated(BlockFx.runArray(fx.get(), sample, Progress.NONE), sr);
        if (after <= -69f) return 0f;
        return Math.max(0f, Math.min(15f, before - after));
    }

    /** Presence: +dB around 4 kHz. */
    static final class Presence extends BlockFx {
        private final Biquad.State s;

        Presence(int sr, float db) { super(256); s = new Biquad.State(Biquad.peaking(sr, 4000, 0.8, db)); }

        @Override protected int algorithmicLatency() { return 0; }

        @Override
        protected void processBlock(float[] in, float[] out) {
            for (int i = 0; i < block; i++) out[i] = s.step(in[i]);
        }
    }

    /** Median RMS (dBFS) of the active parts of a voice sample. */
    public static float speechLevel(float[] x, int sr) {
        int w = sr / 20; // 50 ms
        int frames = x.length / w;
        if (frames < 3) return -20f;
        float[] lv = new float[frames];
        float max = -120f;
        for (int f = 0; f < frames; f++) {
            double a = 0;
            for (int i = f * w; i < (f + 1) * w; i++) a += x[i] * x[i];
            lv[f] = Dsp.gainToDb(Math.sqrt(a / w));
            max = Math.max(max, lv[f]);
        }
        List<Float> act = new ArrayList<>();
        for (float v : lv) if (v > max - 30) act.add(v);
        float[] s = new float[act.size()];
        for (int i = 0; i < s.length; i++) s[i] = act.get(i);
        Arrays.sort(s);
        return s.length == 0 ? -20f : s[s.length / 2];
    }

    // ------------------------------------------------------------------ silence

    /** A silent stretch [start, end) in samples. */
    public static final class Span {
        public final long start, end;

        public Span(long s, long e) { start = s; end = e; }
    }

    /** Streaming finder of pauses longer than minLen below thresholdDb. */
    public static final class SilenceFinder {
        private final int frame;
        private final float thr;
        private final long minLen;
        private final List<Span> spans = new ArrayList<>();
        private long pos, runStart = -1;
        private double acc;
        private int count;

        public SilenceFinder(int sr, float thresholdDb, double minSeconds) {
            frame = sr / 100;
            thr = Dsp.dbToGain(thresholdDb);
            minLen = Math.round(minSeconds * sr);
        }

        public void add(float[] buf, int n) {
            for (int i = 0; i < n; i++) {
                acc += buf[i] * buf[i];
                if (++count == frame) {
                    boolean quiet = Math.sqrt(acc / frame) < thr;
                    long fs = pos - frame + 1;
                    if (quiet && runStart < 0) runStart = fs;
                    else if (!quiet && runStart >= 0) { close(fs); }
                    acc = 0;
                    count = 0;
                }
                pos++;
            }
        }

        private void close(long end) {
            if (end - runStart >= minLen) spans.add(new Span(runStart, end));
            runStart = -1;
        }

        public List<Span> finish() {
            if (runStart >= 0) close(pos);
            return spans;
        }
    }
}
