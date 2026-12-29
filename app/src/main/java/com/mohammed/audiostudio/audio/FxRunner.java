package com.mohammed.audiostudio.audio;

import com.mohammed.audiostudio.dsp.BlockFx;
import com.mohammed.audiostudio.dsp.PauseFinder;
import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Edits;
import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;

import java.io.IOException;

/** Applies a streaming effect to a time range of one track and writes the result as a new source. */
public final class FxRunner {
    private static final int CHUNK = 8192;

    private FxRunner() {}

    /**
     * Render [from, to) of the track (clip gains and fades applied, track gain not), run it
     * through fx with up to `context` samples of lead-in, and return the new source id.
     */
    public static String process(Track track, long from, long to, long context, BlockFx fx,
                                 Sources sources, Progress progress) throws IOException {
        Mixer mixer = new Mixer(sources);
        long start = Math.max(0, from - context);
        long len = to - start;
        int lat = fx.latency();
        long total = len + lat;
        String id = Ids.next();
        float[] in = new float[CHUNK], out = new float[CHUNK];
        boolean ok = false;
        try (SourceWriter w = sources.newWriter(id)) {
            long fed = 0;
            while (fed < total) {
                int n = (int) Math.min(CHUNK, total - fed);
                int real = (int) Math.max(0, Math.min(n, len - fed));
                for (int i = 0; i < n; i++) in[i] = 0f;
                if (real > 0) mixer.addTrack(track, start + fed, in, real, 1f);
                fx.process(in, 0, out, 0, n);
                // Output index j maps to timeline start + j - lat; keep only [from, to).
                for (int i = 0; i < n; ) {
                    long tl = start + fed + i - lat;
                    if (tl < from) { i++; continue; }
                    if (tl >= to) break;
                    int count = (int) Math.min(n - i, to - tl);
                    w.write(out, i, count);
                    i += count;
                }
                fed += n;
                if (!progress.update((float) fed / total)) throw new Progress.Cancelled();
            }
            ok = true;
        } finally {
            if (!ok) {
                //noinspection ResultOfMethodCallIgnored
                sources.file(id).delete();
                //noinspection ResultOfMethodCallIgnored
                sources.peakFile(id).delete();
            }
        }
        return id;
    }

    /**
     * Run a whole-chunk effect over [from, to): the range is cut at quiet moments roughly every
     * 10 seconds, each piece is processed with a little context and the pieces are cross-faded.
     */
    public static String processOffline(Track track, long from, long to, com.mohammed.audiostudio.dsp.OfflineFx fx,
                                        Sources sources, Progress progress) throws IOException {
        final int sr = Project.SAMPLE_RATE;
        final double ratio = fx.ratio();
        final long pad = sr * 15L / 100, xf = sr / 100;
        final long nominal = 10L * sr, search = Math.round(fx.searchSec() * sr);
        long total = to - from;
        long outTotal = Math.round(total * ratio);
        String id = Ids.next();
        boolean ok = false;
        try (SourceWriter w = sources.newWriter(id)) {
            long cs = from, written = 0;
            float[] tail = null;
            while (cs < to) {
                long ce;
                if (to - cs <= nominal + search) ce = to;
                else ce = quietPoint(track, cs + nominal - search, cs + nominal + search, sources);
                long rs = Math.max(0, cs - pad), re = ce + pad + xf;
                float[] in = render(track, rs, (int) (re - rs), sources);
                float[] y = fx.process(in, (double) rs / sr);
                int oStart = (int) Math.round((cs - rs) * ratio);
                long endOut = ce == to ? outTotal : Math.round((ce - from) * ratio);
                int count = (int) Math.max(0, endOut - written);
                float[] piece = new float[count];
                for (int i = 0; i < count; i++) {
                    int k = oStart + i;
                    piece[i] = k >= 0 && k < y.length ? y[k] : 0f;
                }
                if (tail != null) {
                    int n = Math.min(tail.length, count);
                    for (int i = 0; i < n; i++) {
                        float t = (i + 0.5f) / n;
                        piece[i] = piece[i] * t + tail[i] * (1 - t);
                    }
                }
                w.write(piece, 0, count);
                written += count;
                int xfOut = (int) Math.round(xf * ratio);
                tail = new float[xfOut];
                for (int i = 0; i < xfOut; i++) {
                    int k = oStart + count + i;
                    tail[i] = k >= 0 && k < y.length ? y[k] : 0f;
                }
                cs = ce;
                if (!progress.update((float) (cs - from) / total)) throw new Progress.Cancelled();
            }
            ok = true;
        } finally {
            if (!ok) {
                //noinspection ResultOfMethodCallIgnored
                sources.file(id).delete();
                //noinspection ResultOfMethodCallIgnored
                sources.peakFile(id).delete();
            }
        }
        return id;
    }

    /** Quietest 20 ms moment in [a, b) of the track. */
    private static long quietPoint(Track track, long a, long b, Sources sources) {
        int sr = Project.SAMPLE_RATE;
        float[] x = render(track, a, (int) (b - a), sources);
        int w = sr / 50;
        long best = (a + b) / 2;
        double bestE = Double.MAX_VALUE;
        for (int s = 0; s + w <= x.length; s += w / 2) {
            double e = 0;
            for (int i = s; i < s + w; i++) e += x[i] * x[i];
            if (e < bestE) { bestE = e; best = a + s + w / 2; }
        }
        return best;
    }

    /** Turn everything in [from, to) of the track into one clip. The sound stays exactly the same. */
    public static Clip join(Track track, long from, long to, Sources sources, Progress progress) throws IOException {
        String src = process(track, from, to, 0, new com.mohammed.audiostudio.dsp.Dynamics.Gain(0f), sources, progress);
        return replace(track, from, to, src);
    }

    /** Replace [from, to) of the track by a processed source whose length differs. */
    public static Clip replaceStretch(Track track, long from, long to, String sourceId, long newLength) {
        Clip c = new Clip();
        c.id = Ids.next();
        c.src = sourceId;
        c.srcStart = 0;
        c.length = newLength;
        c.fadeIn = Edits.EDGE_FADE;
        c.fadeOut = Edits.EDGE_FADE;
        c.clampFades();
        Edits.replaceStretch(track, from, to, c);
        return c;
    }

    /** Measure [from, to) of the track for finding pauses. Positions it reports start at 0 = from. */
    public static PauseFinder measurePauses(Track track, long from, long to, Sources sources, Progress progress) {
        PauseFinder f = new PauseFinder(Project.SAMPLE_RATE);
        Mixer m = new Mixer(sources);
        float[] buf = new float[CHUNK];
        for (long p = from; p < to; p += CHUNK) {
            int n = (int) Math.min(CHUNK, to - p);
            for (int i = 0; i < n; i++) buf[i] = 0f;
            m.addTrack(track, p, buf, n, 1f);
            f.add(buf, n);
            if (!progress.update((float) (p - from) / (to - from))) throw new Progress.Cancelled();
        }
        return f;
    }

    /**
     * What to cut from [from, to) of the track so that every pause longer than minSeconds ends up
     * keepSeconds long. Positions are on the timeline.
     */
    public static java.util.List<long[]> pauseCuts(PauseFinder f, long from, float thresholdDb, float minSeconds,
            float keepSeconds, boolean skipSmall) {
        java.util.List<long[]> cuts = PauseFinder.cuts(
                f.find(thresholdDb, Math.max(minSeconds, keepSeconds + 0.05f), skipSmall), keepSeconds, Project.SAMPLE_RATE);
        for (long[] c : cuts) { c[0] += from; c[1] += from; }
        return cuts;
    }

    /** Replace [from, to) of the track by the processed source. */
    public static Clip replace(Track track, long from, long to, String sourceId) {
        Clip c = new Clip();
        c.id = Ids.next();
        c.src = sourceId;
        c.srcStart = 0;
        c.start = from;
        c.length = to - from;
        c.fadeIn = Edits.EDGE_FADE;
        c.fadeOut = Edits.EDGE_FADE;
        c.clampFades();
        Edits.insertOverwrite(track, c);
        return c;
    }

    /** Render a piece of one track to an array (for previews and analysis). */
    public static float[] render(Track track, long from, int n, Sources sources) {
        float[] out = new float[Math.max(0, n)];
        new Mixer(sources).addTrack(track, from, out, out.length, 1f);
        return out;
    }

    /** Half a second of lead-in so streaming effects are settled at the start of the range. */
    public static long defaultContext() { return Project.SAMPLE_RATE / 2; }
}
