package com.mohammed.audiostudio.model;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Non-destructive timeline edits. Positions are in samples. */
public final class Edits {
    /** Short fade added at every cut so edits never click (2 ms at 48 kHz). */
    public static final int EDGE_FADE = 96;
    /** Shortest clip allowed after trimming (10 ms). */
    public static final long MIN_LENGTH = 480;

    private Edits() {}

    /** Remove audio in [a, b) from a track without moving anything else. */
    public static void carve(Track t, long a, long b) {
        if (b <= a) return;
        List<Clip> add = new ArrayList<>();
        Iterator<Clip> it = t.clips.iterator();
        while (it.hasNext()) {
            Clip c = it.next();
            long cs = c.start, ce = c.end();
            if (ce <= a || cs >= b) continue;
            if (cs >= a && ce <= b) { it.remove(); continue; }
            if (cs < a && ce > b) {
                Clip right = c.copy();
                right.id = Ids.next();
                long delta = b - cs;
                right.srcStart += delta;
                right.start = b;
                right.length = ce - b;
                right.fadeIn = EDGE_FADE;
                right.clampFades();
                add.add(right);
                c.length = a - cs;
                c.fadeOut = EDGE_FADE;
                c.clampFades();
                continue;
            }
            if (cs < a) {
                c.length = a - cs;
                c.fadeOut = EDGE_FADE;
                c.clampFades();
            } else {
                long delta = b - cs;
                c.srcStart += delta;
                c.start = b;
                c.length -= delta;
                c.fadeIn = EDGE_FADE;
                c.clampFades();
            }
        }
        t.clips.addAll(add);
        t.clips.removeIf(c -> c.length <= 0);
        t.sort();
    }

    /** Place a clip, replacing whatever was under it on the same track. */
    public static void insertOverwrite(Track t, Clip c) {
        carve(t, c.start, c.end());
        t.clips.add(c);
        t.sort();
    }

    /** Delete [a, b) on every track and close the gap. */
    public static void rippleDelete(Project p, long a, long b) {
        if (b <= a) return;
        long len = b - a;
        for (Track t : p.tracks) {
            carve(t, a, b);
            for (Clip c : t.clips) if (c.start >= b) c.start -= len;
            t.sort();
        }
    }

    /** Delete [a, b) on one track and pull its later clips left. */
    public static void rippleDeleteTrack(Track t, long a, long b) {
        if (b <= a) return;
        long len = b - a;
        carve(t, a, b);
        for (Clip c : t.clips) if (c.start >= b) c.start -= len;
        t.sort();
    }

    /** Replace [a, b) on one track by a clip of a different length, moving later clips. */
    public static void replaceStretch(Track t, long a, long b, Clip c) {
        long delta = c.length - (b - a);
        carve(t, a, b);
        for (Clip o : t.clips) if (o.start >= b) o.start += delta;
        c.start = a;
        t.clips.add(c);
        t.sort();
    }

    /** Split every clip on the track that contains pos. Returns the right-hand pieces. */
    public static List<Clip> splitAt(Track t, long pos) {
        List<Clip> rights = new ArrayList<>();
        for (Clip c : new ArrayList<>(t.clips)) {
            if (pos <= c.start + MIN_LENGTH / 2 || pos >= c.end() - MIN_LENGTH / 2) continue;
            Clip right = c.copy();
            right.id = Ids.next();
            long delta = pos - c.start;
            right.srcStart += delta;
            right.start = pos;
            right.length = c.length - delta;
            right.fadeIn = EDGE_FADE;
            right.clampFades();
            c.length = delta;
            c.fadeOut = EDGE_FADE;
            c.clampFades();
            t.clips.add(right);
            rights.add(right);
        }
        t.sort();
        return rights;
    }

    /** Move the clip's left edge to newStart (timeline), keeping the audio in place. */
    public static void trimStart(Clip c, long newStart) {
        long minStart = c.start - c.srcStart;          // cannot go before the source start
        long maxStart = c.end() - MIN_LENGTH;
        newStart = Math.max(Math.max(0, minStart), Math.min(maxStart, newStart));
        long delta = newStart - c.start;
        c.srcStart += delta;
        c.start = newStart;
        c.length -= delta;
        c.clampFades();
    }

    /** Move the clip's right edge to newEnd (timeline). */
    public static void trimEnd(Clip c, long newEnd, long sourceLength) {
        long maxEnd = c.start + (sourceLength - c.srcStart);
        long minEnd = c.start + MIN_LENGTH;
        newEnd = Math.max(minEnd, Math.min(maxEnd, newEnd));
        c.length = newEnd - c.start;
        c.clampFades();
    }

    /** Copy a clip to just after itself (replacing what is there). */
    public static Clip duplicate(Track t, Clip c) {
        Clip d = c.copy();
        d.id = Ids.next();
        d.start = c.end();
        insertOverwrite(t, d);
        return d;
    }

    /** Copy of the audio in [a, b) of a track, as clips positioned relative to a. */
    public static List<Clip> copyRange(Track t, long a, long b) {
        List<Clip> out = new ArrayList<>();
        for (Clip c : t.clips) {
            if (c.end() <= a || c.start >= b) continue;
            Clip d = c.copy();
            long s = Math.max(a, c.start), e = Math.min(b, c.end());
            d.srcStart = c.srcStart + (s - c.start);
            d.length = e - s;
            d.start = s - a;
            if (s > c.start) d.fadeIn = EDGE_FADE;
            if (e < c.end()) d.fadeOut = EDGE_FADE;
            d.clampFades();
            out.add(d);
        }
        return out;
    }

    /** Place copied clips at pos (replacing what is under them). Returns the placed clips. */
    public static List<Clip> paste(Track t, List<Clip> clip, long pos) {
        List<Clip> placed = new ArrayList<>();
        for (Clip c : clip) {
            Clip d = c.copy();
            d.id = Ids.next();
            d.start = pos + c.start;
            insertOverwrite(t, d);
            placed.add(d);
        }
        return placed;
    }

    // ------------------------------------------------------------------ joining pieces

    /** Clips of the track that touch [a, b). */
    public static int countIn(Track t, long a, long b) {
        int n = 0;
        for (Clip c : t.clips) if (c.end() > a && c.start < b) n++;
        return n;
    }

    /** From the start of the first to the end of the last clip that touches [a, b), or null. */
    public static long[] spanOf(Track t, long a, long b) {
        long lo = Long.MAX_VALUE, hi = Long.MIN_VALUE;
        for (Clip c : t.clips) {
            if (c.end() <= a || c.start >= b) continue;
            lo = Math.min(lo, c.start);
            hi = Math.max(hi, c.end());
        }
        return hi > lo ? new long[]{lo, hi} : null;
    }

    /** Total empty time between the clips inside [a, b). */
    public static long gapsIn(Track t, long a, long b) {
        t.sort();
        long at = -1, gaps = 0;
        for (Clip c : t.clips) {
            if (c.end() <= a || c.start >= b) continue;
            if (at >= 0 && c.start > at) gaps += c.start - at;
            at = Math.max(at, c.end());
        }
        return gaps;
    }

    /** Pull the clips inside [a, b) together so no empty time is left; later clips follow. Returns the time removed. */
    public static long closeGaps(Track t, long a, long b) {
        t.sort();
        long at = -1, removed = 0;
        for (Clip c : t.clips) {
            if (c.end() <= a) continue;
            boolean inside = c.start < b;
            long s = c.start - removed;
            if (inside && at >= 0 && s > at) { removed += s - at; s = at; }
            c.start = s;
            if (inside) at = Math.max(at, c.end());
        }
        t.sort();
        return removed;
    }

    /** Where a moment lands after the cuts [from, to) (sorted, not overlapping) were taken out. */
    public static long afterCuts(long pos, List<long[]> cuts) {
        long shift = 0;
        for (long[] c : cuts) {
            if (pos <= c[0]) break;
            shift += Math.min(pos, c[1]) - c[0];
        }
        return pos - shift;
    }

    /** The other way around: where a moment of the shortened sound was before the cuts. */
    public static long beforeCuts(long pos, List<long[]> cuts) {
        for (long[] c : cuts) {
            if (pos < c[0]) break;
            pos += c[1] - c[0];
        }
        return pos;
    }

    /** Sound effects stay on the words they were put on when pauses are taken out of the voice. */
    public static void followCuts(Project p, Track voice, List<long[]> cuts) {
        for (Track t : p.tracks) {
            if (!t.sfx || t == voice) continue;
            for (Clip c : t.clips) c.start = afterCuts(c.start, cuts);
            t.sort();
        }
    }

    /** An effects track that is free in [pos, pos + len), made when there is none. */
    public static Track sfxTrackFor(Project p, long pos, long len) {
        int n = 0;
        for (Track t : p.tracks) {
            if (!t.sfx) continue;
            n++;
            if (countIn(t, pos, pos + len) == 0) return t;
        }
        Track t = p.addTrack(n == 0 ? "مؤثرات" : "مؤثرات " + (n + 1));
        t.sfx = true;
        return t;
    }

    /**
     * Put a clip at another place in its track's order (0 = first), CapCut style: afterwards all
     * the clips sit back to back, starting where the first clip started.
     */
    public static void reorder(Track t, String clipId, int index) {
        t.sort();
        Clip c = t.find(clipId);
        if (c == null || t.clips.isEmpty()) return;
        long at = t.clips.get(0).start;
        t.clips.remove(c);
        t.clips.add(Math.max(0, Math.min(index, t.clips.size())), c);
        for (Clip k : t.clips) {
            k.start = at;
            at = k.end();
        }
    }

    /**
     * Move a clip to another track, into its order at index: it starts where the clip before it
     * ends (or where it was, when it goes first), and the clips after it move right just enough
     * that nothing overlaps. The track it left keeps its other clips where they were.
     */
    public static void moveToTrack(Track from, Track to, String clipId, int index) {
        Clip c = from.find(clipId);
        if (c == null) return;
        from.clips.remove(c);
        to.sort();
        index = Math.max(0, Math.min(index, to.clips.size()));
        if (index > 0) c.start = to.clips.get(index - 1).end();
        else if (!to.clips.isEmpty()) c.start = Math.min(c.start, Math.max(0, to.clips.get(0).start - c.length));
        long end = c.end();
        for (int i = index; i < to.clips.size(); i++) {
            Clip k = to.clips.get(i);
            if (k.start >= end) break;
            long shift = end - k.start;
            for (int j = i; j < to.clips.size(); j++) to.clips.get(j).start += shift;
            break;
        }
        to.clips.add(index, c);
        to.sort();
    }

    /** Clip under a timeline position on a track, or null. */
    public static Clip clipAt(Track t, long pos) {
        Clip best = null;
        for (Clip c : t.clips) if (pos >= c.start && pos < c.end()) best = c; // later clips draw on top
        return best;
    }

    /** The takes in a part recording, as clips on the part (first pass first). */
    public static List<Clip> partTakes(String src, long from, long to, long recorded, boolean loop, long lat) {
        List<Clip> out = new java.util.ArrayList<>();
        long len = to - from;
        if (len <= 0) return out;
        for (int p = 0; ; p++) {
            long off = (loop ? p * len : 0) + lat;
            if (off + len > recorded) {
                // Stopped before the end of the part: keep what there is, if it is the only take.
                long have = recorded - off;
                if (out.isEmpty() && have >= MIN_LENGTH) out.add(takeClip(src, from, off, have, loop ? p + 1 : 0));
                break;
            }
            out.add(takeClip(src, from, off, len, loop ? p + 1 : 0));
            if (!loop) break;
        }
        return out;
    }

    private static Clip takeClip(String src, long from, long off, long len, int no) {
        Clip c = new Clip();
        c.id = Ids.next();
        c.src = src;
        c.srcStart = off;
        c.start = from;
        c.length = len;
        c.takeNo = no;
        // A little longer than a normal edge, so going in and out of the part is smooth.
        c.fadeIn = Project.SAMPLE_RATE / 200;
        c.fadeOut = Project.SAMPLE_RATE / 200;
        c.clampFades();
        return c;
    }

}
