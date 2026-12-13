package com.mohammed.audiostudio.audio;

import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Track;

import java.util.List;

/**
 * Renders tracks to mono float samples. Not thread safe: give each thread its own Mixer and
 * an immutable snapshot of the tracks.
 */
public final class Mixer {
    private final Sources sources;
    private float[] tmp = new float[4096];

    public Mixer(Sources sources) { this.sources = sources; }

    /** Clear out, then add every audible track with its gain. */
    public void renderMix(List<Track> tracks, long pos, float[] out, int n, String excludeTrackId) {
        for (int i = 0; i < n; i++) out[i] = 0f;
        boolean anySolo = false;
        for (Track t : tracks) if (t.solo) anySolo = true;
        for (Track t : tracks) {
            if (t.mute || (anySolo && !t.solo)) continue;
            if (excludeTrackId != null && excludeTrackId.equals(t.id)) continue;
            addTrack(t, pos, out, n, Dsp.dbToGain(t.gainDb));
        }
    }

    /** Add one track (clip gains and fades applied) scaled by gain. */
    public void addTrack(Track t, long pos, float[] out, int n, float gain) {
        long end = pos + n;
        for (Clip c : t.clips) {
            if (c.end() <= pos || c.start >= end) continue;
            long from = Math.max(pos, c.start), to = Math.min(end, c.end());
            int count = (int) (to - from);
            if (tmp.length < count) tmp = new float[count];
            sources.read(c.src, c.srcStart + (from - c.start), tmp, 0, count);
            float g = gain * Dsp.dbToGain(c.gainDb);
            int outOff = (int) (from - pos);
            long inClip = from - c.start;
            boolean fades = c.fadeIn > 0 || c.fadeOut > 0;
            for (int i = 0; i < count; i++) {
                float s = tmp[i] * g;
                if (fades) {
                    long k = inClip + i;
                    if (c.fadeIn > 0 && k < c.fadeIn) s *= Dsp.fadeCurve((float) k / c.fadeIn);
                    long fromEnd = c.length - 1 - k;
                    if (c.fadeOut > 0 && fromEnd < c.fadeOut) s *= Dsp.fadeCurve((float) fromEnd / c.fadeOut);
                }
                out[outOff + i] += s;
            }
        }
    }
}
