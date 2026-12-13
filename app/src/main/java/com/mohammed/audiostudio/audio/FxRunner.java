package com.mohammed.audiostudio.audio;

import com.mohammed.audiostudio.dsp.BlockFx;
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
