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

    /** Clip under a timeline position on a track, or null. */
    public static Clip clipAt(Track t, long pos) {
        Clip best = null;
        for (Clip c : t.clips) if (pos >= c.start && pos < c.end()) best = c; // later clips draw on top
        return best;
    }
}
