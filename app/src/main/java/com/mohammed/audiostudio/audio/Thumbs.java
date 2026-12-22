package com.mohammed.audiostudio.audio;

import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/** Waveform pictures for the project list, made from the saved peaks (no audio is read). */
public final class Thumbs {
    private static final Map<String, float[]> cache = new HashMap<>();

    private Thumbs() {}

    private static String key(Project p) { return p.id + "@" + p.modified; }

    public static synchronized float[] cached(Project p) { return cache.get(key(p)); }

    /** 0..1 for each of n equal parts of the project. */
    public static float[] make(Project p, File sources, File shared, int n) {
        float[] out = new float[n];
        long total = p.duration();
        if (total <= 0) return out;
        boolean voice = false;
        for (Track t : p.tracks) if (!t.loop && !t.clips.isEmpty()) voice = true;
        Map<String, float[]> peaks = new HashMap<>();
        for (Track t : p.tracks) {
            if (t.click || t.mute || voice && t.loop) continue;
            for (Clip c : t.clips) {
                float[] pk = peaks.get(c.src);
                if (pk == null) {
                    File f = new File(sources, c.src + ".pk");
                    if (!f.exists()) f = new File(shared, c.src + ".pk");
                    pk = f.exists() ? Sources.readPeaks(f) : null;
                    if (pk == null) pk = new float[0];
                    peaks.put(c.src, pk);
                }
                float g = Dsp.dbToGain(c.gainDb + t.gainDb);
                for (int i = 0; i < n; i++) {
                    long a = Math.max(c.start, total * i / n), b = Math.min(c.end(), total * (i + 1) / n);
                    if (b <= a) continue;
                    int k0 = (int) ((a - c.start + c.srcStart) / SourceWriter.PEAK_BLOCK), k1 = (int) ((b - c.start + c.srcStart) / SourceWriter.PEAK_BLOCK);
                    float m = 0;
                    for (int k = k0; k <= k1 && k < pk.length; k++) m = Math.max(m, pk[k]);
                    out[i] = Math.max(out[i], m * g);
                }
            }
        }
        // Quiet recordings get a readable picture too: relative to their own loudest moment.
        float top = 0;
        for (float v : out) top = Math.max(top, v);
        if (top > 1e-5f) for (int i = 0; i < n; i++)
            out[i] = (float) Math.pow(Math.max(0, 1 + Dsp.gainToDb(out[i] / top) / 36f), 1.6);
        synchronized (Thumbs.class) {
            if (cache.size() > 200) cache.clear();
            cache.put(key(p), out);
        }
        return out;
    }
}
