package com.mohammed.audiostudio.dsp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Finds the pauses in speech. The sound is measured once (level and "is this a voice" for every
 * 10 ms); after that find() is instant, so sliders can show the result while they move.
 *
 * A mouth click or a breath in the middle of a pause does not split it, and the soft start and
 * end of words stay with the word.
 */
public final class PauseFinder {
    public static final int FRAMES_PER_SEC = 100;

    /** A pause [start, end) in samples. */
    public static final class Span {
        public final long start, end;

        public Span(long s, long e) { start = s; end = e; }
    }

    private static final int LOW_SR = 6000;             // enough to hear the pitch of a voice
    private static final int LOW_WIN = LOW_SR * 3 / 100; // 30 ms
    private static final float VOICED = 0.55f;

    private final int frame, decimate;
    private float[] db = new float[1024], voiced = new float[1024];
    private int count;
    private long samples;
    // measuring
    private double acc;
    private int inFrame;
    private float lowSum;
    private int lowCount;
    private final float[] low = new float[LOW_WIN];
    private int lowAt;

    public PauseFinder(int sr) {
        frame = sr / FRAMES_PER_SEC;
        decimate = sr / LOW_SR;
    }

    public void add(float[] x, int n) {
        for (int i = 0; i < n; i++) {
            acc += (double) x[i] * x[i];
            lowSum += x[i];
            if (++lowCount == decimate) {
                low[lowAt] = lowSum / decimate;
                if (++lowAt == LOW_WIN) lowAt = 0;
                lowSum = 0f;
                lowCount = 0;
            }
            if (++inFrame == frame) endFrame();
        }
        samples += n;
    }

    private void endFrame() {
        if (count == db.length) { db = Arrays.copyOf(db, count * 2); voiced = Arrays.copyOf(voiced, count * 2); }
        db[count] = Math.max(-120f, Dsp.gainToDb(Math.sqrt(acc / frame)));
        voiced[count] = db[count] > -75f ? periodicity() : 0f;
        count++;
        acc = 0;
        inFrame = 0;
    }

    /** How strongly the last 30 ms repeat at a pitch between 75 and 400 Hz (0..1). */
    private float periodicity() {
        float[] x = new float[LOW_WIN];
        float mean = 0;
        for (int i = 0; i < LOW_WIN; i++) { x[i] = low[(lowAt + i) % LOW_WIN]; mean += x[i]; }
        mean /= LOW_WIN;
        for (int i = 0; i < LOW_WIN; i++) x[i] -= mean;
        float best = 0;
        for (int lag = LOW_SR / 400; lag <= LOW_SR / 75; lag++) {
            float xy = 0, xx = 1e-12f, yy = 1e-12f;
            for (int i = 0; i + lag < LOW_WIN; i++) {
                xy += x[i] * x[i + lag];
                xx += x[i] * x[i];
                yy += x[i + lag] * x[i + lag];
            }
            float c = (float) (xy / Math.sqrt((double) xx * yy));
            if (c > best) best = c;
        }
        return best;
    }

    private float p10, p90;
    private int measured = -1;

    private float noise() { measure(); return p10; }

    private float speech() { measure(); return p90; }

    private void measure() {
        if (measured == count) return;
        measured = count;
        p10 = percentile(0.1f);
        p90 = percentile(0.9f);
    }

    private float percentile(float share) {
        // Only real sound counts: gaps between clips say nothing about the room.
        float[] s = new float[count];
        int n = 0;
        for (int i = 0; i < count; i++) if (db[i] > -119f) s[n++] = db[i];
        if (n == 0) return -120f;
        Arrays.sort(s, 0, n);
        return s[Math.min(n - 1, (int) (n * share))];
    }

    /** Level below which it is a pause, measured from this recording. */
    public float autoThresholdDb() {
        if (count < 20) return -45f;
        float noise = noise(), speech = speech();
        // A cleaned recording has almost no noise, but what is left of it in the pauses is still
        // not speech: never look for pauses more than 38 dB below the voice.
        // In a loud room there is little space between the two, so stay in the middle of it.
        float thr = Math.min(Math.max(noise + 9f, speech - 38f), Math.max(speech - 12f, (noise + speech) / 2));
        return Math.max(-75f, Math.min(-20f, thr));
    }

    /**
     * @param minSeconds   shortest pause to report
     * @param skipSmall    ignore clicks and breaths inside a pause
     */
    public List<Span> find(float thresholdDb, double minSeconds, boolean skipSmall) {
        boolean[] loud = new boolean[count];
        for (int i = 0; i < count; i++) loud[i] = db[i] >= thresholdDb;
        if (skipSmall) dropSmall(loud, thresholdDb);
        keepSoftEdges(loud, thresholdDb);
        List<Span> out = new ArrayList<>();
        long min = Math.round(minSeconds * FRAMES_PER_SEC);
        for (int i = 0; i < count; ) {
            if (loud[i]) { i++; continue; }
            int e = i;
            while (e < count && !loud[e]) e++;
            if (e - i >= min) out.add(new Span((long) i * frame, e == count ? samples : (long) e * frame));
            i = e;
        }
        return out;
    }

    private static final int CLICK = 6, BREATH = 55, ALONE = 12; // in frames of 10 ms

    private void dropSmall(boolean[] loud, float thr) {
        float speech = speech();
        // Clicks first, so that a click beside a breath does not hide it.
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < count; ) {
                if (!loud[i]) { i++; continue; }
                int e = i;
                float peak = -120f;
                int voice = 0;
                while (e < count && loud[e]) {
                    peak = Math.max(peak, db[e]);
                    if (voiced[e] > VOICED) voice++;
                    e++;
                }
                int len = e - i;
                boolean alone = quiet(loud, i - ALONE, i) && quiet(loud, e, e + ALONE);
                boolean click = len <= CLICK && voice <= len / 2;
                boolean breath = pass == 1 && len <= BREATH && voice * 4 <= len
                        && peak < Math.max(Math.min(thr + 14f, speech - 12f), speech - 18f);
                if (alone && (click || breath)) Arrays.fill(loud, i, e, false);
                i = e;
            }
        }
    }

    private boolean quiet(boolean[] loud, int a, int b) {
        for (int i = Math.max(0, a); i < Math.min(count, b); i++) if (loud[i]) return false;
        return true;
    }

    /** Words fade in and out below the threshold (s, f, h): give up to 120 ms back to them. */
    private void keepSoftEdges(boolean[] loud, float thr) {
        float soft = Math.max(thr - 8f, noise() + 4f);
        boolean[] was = loud.clone();
        for (int i = 0; i < count; i++) {
            if (!was[i]) continue;
            if (i > 0 && !was[i - 1]) for (int k = i - 1; k >= Math.max(0, i - 12) && !was[k] && db[k] > soft; k--) loud[k] = true;
            if (i + 1 < count && !was[i + 1]) for (int k = i + 1; k < Math.min(count, i + 13) && !was[k] && db[k] > soft; k++) loud[k] = true;
        }
    }

    /**
     * The parts to cut so that every pause ends up `keep` seconds long. More is left after a word
     * than before the next one, because words die away slowly.
     */
    public static List<long[]> cuts(List<Span> pauses, float keep, int sr) {
        long after = Math.round(keep * 0.6 * sr), before = Math.round(keep * 0.4 * sr);
        List<long[]> cuts = new ArrayList<>();
        for (Span s : pauses) {
            long a = s.start + after, b = s.end - before;
            if (b - a >= sr / 20) cuts.add(new long[]{a, b});
        }
        return cuts;
    }
}
