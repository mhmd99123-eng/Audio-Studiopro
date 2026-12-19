package com.mohammed.audiostudio.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class EditsTest {
    private static Clip clip(String src, long start, long len) {
        Clip c = new Clip();
        c.id = Ids.next(); c.src = src; c.start = start; c.length = len;
        return c;
    }

    @Test public void carveMiddleSplitsClip() {
        Track t = new Track();
        t.clips.add(clip("a", 1000, 10000));
        Edits.carve(t, 4000, 6000);
        assertEquals(2, t.clips.size());
        assertEquals(1000, t.clips.get(0).start);
        assertEquals(3000, t.clips.get(0).length);
        assertEquals(6000, t.clips.get(1).start);
        assertEquals(5000, t.clips.get(1).srcStart);
        assertEquals(5000, t.clips.get(1).length);
    }

    @Test public void insertOverwriteReplaces() {
        Track t = new Track();
        t.clips.add(clip("a", 0, 10000));
        Edits.insertOverwrite(t, clip("b", 2000, 3000));
        assertEquals(3, t.clips.size());
        assertEquals("b", t.clips.get(1).src);
        assertEquals(5000, t.clips.get(2).start);
        assertEquals(5000, t.clips.get(2).srcStart);
    }

    @Test public void rippleDeleteClosesGap() {
        Project p = new Project();
        Track t = p.addTrack("x");
        t.clips.add(clip("a", 0, 10000));
        t.clips.add(clip("b", 12000, 1000));
        Edits.rippleDelete(p, 2000, 4000);
        assertEquals(3, t.clips.size());
        assertEquals(2000, t.clips.get(0).length);
        assertEquals(2000, t.clips.get(1).start);
        assertEquals(4000, t.clips.get(1).srcStart);
        assertEquals(10000, t.clips.get(2).start);
        assertEquals(11000, t.end());
    }

    @Test public void splitAndTrim() {
        Track t = new Track();
        Clip c = clip("a", 1000, 9000);
        t.clips.add(c);
        assertEquals(1, Edits.splitAt(t, 4000).size());
        assertEquals(2, t.clips.size());
        assertEquals(3000, t.clips.get(0).length);
        Clip r = t.clips.get(1);
        Edits.trimStart(r, 0);            // cannot go before its source start
        assertEquals(1000, r.start);
        assertEquals(0, r.srcStart);
        Edits.trimEnd(r, 1_000_000, 9000);
        assertEquals(9000, r.length);
        assertNull(Edits.clipAt(t, 500));
        assertTrue(Edits.clipAt(t, 5000) != null);
    }

    @Test public void stretchReplaceMovesLaterClips() {
        Track t = new Track();
        t.clips.add(clip("a", 0, 10000));
        t.clips.add(clip("b", 12000, 1000));
        Clip c = clip("n", 0, 3000);
        Edits.replaceStretch(t, 2000, 6000, c);   // 4000 samples become 3000
        assertEquals(2000, c.start);
        assertEquals(11000, t.clips.get(t.clips.size() - 1).start);
        Edits.rippleDeleteTrack(t, 0, 1000);
        assertEquals(10000, t.clips.get(t.clips.size() - 1).start);
    }

    @Test public void copyAndPasteBetweenTracks() {
        Track a = new Track();
        a.clips.add(clip("x", 1000, 9000));
        java.util.List<Clip> copied = Edits.copyRange(a, 3000, 5000);
        assertEquals(1, copied.size());
        assertEquals(0, copied.get(0).start);
        assertEquals(2000, copied.get(0).srcStart);
        assertEquals(2000, copied.get(0).length);
        Track b = new Track();
        Edits.paste(b, copied, 20000);
        assertEquals(20000, b.clips.get(0).start);
        assertEquals(22000, b.end());
    }

    @Test public void reorderPacksBackToBack() {
        Track t = new Track();
        Clip a = clip("a", 1000, 500), b = clip("b", 3000, 700), c = clip("c", 9000, 300);
        t.clips.add(a); t.clips.add(b); t.clips.add(c);
        Edits.reorder(t, c.id, 0);
        assertEquals("c", t.clips.get(0).src);
        assertEquals(1000, t.clips.get(0).start);
        assertEquals("a", t.clips.get(1).src);
        assertEquals(1300, t.clips.get(1).start);
        assertEquals("b", t.clips.get(2).src);
        assertEquals(1800, t.clips.get(2).start);
        Edits.reorder(t, c.id, 2);
        assertEquals("c", t.clips.get(2).src);
        assertEquals(2200, t.clips.get(2).start);
    }

    @Test public void moveToTrackMakesRoom() {
        Track from = new Track(), to = new Track();
        Clip x = clip("x", 500, 1000);
        from.clips.add(x);
        to.clips.add(clip("a", 0, 2000));
        to.clips.add(clip("b", 2500, 1000));
        to.clips.add(clip("c", 8000, 1000));
        Edits.moveToTrack(from, to, x.id, 1);
        assertTrue(from.clips.isEmpty());
        assertEquals("x", to.clips.get(1).src);
        assertEquals(2000, to.clips.get(1).start);
        assertEquals(3000, to.clips.get(2).start);   // b pushed right just enough
        assertEquals(8500, to.clips.get(3).start);   // and what follows keeps its spacing
    }
}
