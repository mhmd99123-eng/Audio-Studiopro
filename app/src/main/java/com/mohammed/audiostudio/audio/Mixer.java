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

    // Ducking state (voice activity 0..1, kept across blocks).
    private float activity;
    private int holdLeft;
    private float[] duckBuf = new float[4096];
    private static final int SUB = 256;

    /** Clear out, then add every audible track with its gain. Ducked tracks dip under the voice. */
    public void renderMix(List<Track> tracks, long pos, float[] out, int n, String excludeTrackId) {
        for (int i = 0; i < n; i++) out[i] = 0f;
        boolean anySolo = false;
        for (Track t : tracks) if (t.solo) anySolo = true;
        boolean anyDuck = false;
        for (Track t : tracks) {
            if (t.mute || (anySolo && !t.solo)) continue;
            if (excludeTrackId != null && excludeTrackId.equals(t.id)) continue;
            if (t.duck) { anyDuck = true; continue; }
            if (t.sfx) continue;
            addTrack(t, pos, out, n, Dsp.dbToGain(t.gainDb));
        }
        if (anyDuck) addDucked(tracks, pos, out, n, excludeTrackId, anySolo);
        // Sound effects come last: only the voice turns the music down, not a click or a whoosh.
        for (Track t : tracks) {
            if (!t.sfx || t.duck || t.mute || (anySolo && !t.solo)) continue;
            if (excludeTrackId != null && excludeTrackId.equals(t.id)) continue;
            addTrack(t, pos, out, n, Dsp.dbToGain(t.gainDb));
        }
    }

    private void addDucked(List<Track> tracks, long pos, float[] out, int n, String excludeTrackId, boolean anySolo) {
        if (duckBuf.length < n) duckBuf = new float[n];
        // Voice activity from what is already in the mix.
        float[] act = new float[n];
        final int sr = com.mohammed.audiostudio.model.Project.SAMPLE_RATE;
        float up = (float) (1 - Math.exp(-1.0 / (sr * 0.03))), down = (float) (1 - Math.exp(-1.0 / (sr * 0.4)));
        float thr = Dsp.dbToGain(-42f);
        int hold = sr / 4;
        for (int s0 = 0; s0 < n; s0 += SUB) {
            int e = Math.min(n, s0 + SUB);
            double acc = 0;
            for (int i = s0; i < e; i++) acc += out[i] * out[i];
            boolean voice = Math.sqrt(acc / Math.max(1, e - s0)) > thr;
            if (voice) holdLeft = hold; else holdLeft = Math.max(0, holdLeft - (e - s0));
            float target = voice || holdLeft > 0 ? 1f : 0f;
            for (int i = s0; i < e; i++) {
                activity += (target - activity) * (target > activity ? up : down);
                act[i] = activity;
            }
        }
        for (Track t : tracks) {
            if (!t.duck || t.mute || (anySolo && !t.solo)) continue;
            if (excludeTrackId != null && excludeTrackId.equals(t.id)) continue;
            for (int i = 0; i < n; i++) duckBuf[i] = 0f;
            addTrack(t, pos, duckBuf, n, Dsp.dbToGain(t.gainDb));
            float low = Dsp.dbToGain(t.duckDb);
            for (int i = 0; i < n; i++) out[i] += duckBuf[i] * (1f + (low - 1f) * act[i]);
        }
    }

    /** Add one track (clip gains and fades applied) scaled by gain. Looping tracks repeat. */
    public void addTrack(Track t, long pos, float[] out, int n, float gain) {
        long len = t.loopLength();
        if (len <= 0) { addTrackOnce(t, pos, out, n, gain); return; }
        int done = 0;
        while (done < n) {
            long p = pos + done;
            long local = Math.floorMod(p, len);
            int count = (int) Math.min(n - done, len - local);
            if (p < 0) count = (int) Math.min(n - done, -p);   // nothing before the start
            if (p >= 0) addTrackOnceAt(t, local, out, done, count, gain);
            done += count;
        }
    }

    private float[] loopTmp = new float[4096];

    private void addTrackOnceAt(Track t, long pos, float[] out, int off, int n, float gain) {
        if (off == 0) { addTrackOnce(t, pos, out, n, gain); return; }
        if (loopTmp.length < n) loopTmp = new float[n];
        java.util.Arrays.fill(loopTmp, 0, n, 0f);
        addTrackOnce(t, pos, loopTmp, n, gain);
        for (int i = 0; i < n; i++) out[off + i] += loopTmp[i];
    }

    private void addTrackOnce(Track t, long pos, float[] out, int n, float gain) {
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
