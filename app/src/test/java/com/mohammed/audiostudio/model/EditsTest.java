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

    @Test public void spanAndGapsOfPieces() {
        Track t = new Track();
        t.clips.add(clip("a", 1000, 500));
        t.clips.add(clip("b", 2000, 700));
        t.clips.add(clip("c", 2700, 300));
        assertEquals(3, Edits.countIn(t, 0, Long.MAX_VALUE));
        assertEquals(1000, Edits.spanOf(t, 0, Long.MAX_VALUE)[0]);
        assertEquals(3000, Edits.spanOf(t, 0, Long.MAX_VALUE)[1]);
        assertEquals(500, Edits.gapsIn(t, 0, Long.MAX_VALUE));
        assertEquals(2, Edits.countIn(t, 1600, 2800));
        assertNull(Edits.spanOf(t, 0, 900));
    }

    @Test public void closeGapsPullsLaterClipsToo() {
        Track t = new Track();
        t.clips.add(clip("a", 1000, 500));
        t.clips.add(clip("b", 2000, 700));
        t.clips.add(clip("c", 3000, 100));
        t.clips.add(clip("d", 9000, 100));       // outside: moves along, keeps its own distance
        assertEquals(800, Edits.closeGaps(t, 1000, 3100));
        assertEquals(1500, t.clips.get(1).start);
        assertEquals(2200, t.clips.get(2).start);
        assertEquals(8200, t.clips.get(3).start);
        assertEquals(0, Edits.gapsIn(t, 1000, 2300));
    }

    @Test public void effectsFollowTheVoiceAfterCuts() {
        Project p = new Project();
        Track voice = p.addTrack("voice"), music = p.addTrack("music");
        Clip m = clip("m", 5000, 100);
        music.clips.add(m);
        Track fx = Edits.sfxTrackFor(p, 6000, 100);
        assertTrue(fx.sfx);
        Clip before = clip("x", 500, 50), inside = clip("y", 2500, 50), after = clip("z", 6000, 50);
        fx.clips.add(before); fx.clips.add(inside); fx.clips.add(after);
        java.util.List<long[]> cuts = new java.util.ArrayList<>();
        cuts.add(new long[]{2000, 3000});
        cuts.add(new long[]{4000, 4500});
        Edits.followCuts(p, voice, cuts);
        assertEquals(500, before.start);
        assertEquals(2000, inside.start);
        assertEquals(4500, after.start);
        assertEquals(5000, m.start);
    }

    @Test public void effectsNeverCoverEachOther() {
        Project p = new Project();
        p.addTrack("voice");
        Track a = Edits.sfxTrackFor(p, 1000, 500);
        a.clips.add(clip("x", 1000, 500));
        assertTrue(a == Edits.sfxTrackFor(p, 1500, 500));   // free right after
        Track b = Edits.sfxTrackFor(p, 1200, 500);
        assertTrue(a != b);
        assertEquals(3, p.tracks.size());
    }

    @Test public void effectsTrackIsRemembered() throws Exception {
        Project p = Project.create("x");
        Edits.sfxTrackFor(p, 0, 10);
        Project q = Project.fromJson(p.toJson());
        assertTrue(q.tracks.get(1).sfx);
        assertTrue(!q.tracks.get(0).sfx);
    }

    @Test public void partTakesOnePerFullPass() {
        long from = 48000, to = 96000, len = to - from, lat = 7200;
        java.util.List<Clip> t = Edits.partTakes("rec", from, to, 3 * len + lat + 100, true, lat);
        assertEquals(3, t.size());
        for (int i = 0; i < 3; i++) {
            assertEquals(from, t.get(i).start);
            assertEquals(len, t.get(i).length);
            assertEquals(i * len + lat, t.get(i).srcStart);
            assertEquals(i + 1, t.get(i).takeNo);
        }
    }

    @Test public void partTakesSingleAndStoppedEarly() {
        java.util.List<Clip> one = Edits.partTakes("rec", 1000, 49000, 48000 + 9000, false, 4800);
        assertEquals(1, one.size());
        assertEquals(4800, one.get(0).srcStart);
        assertEquals(48000, one.get(0).length);
        assertEquals(0, one.get(0).takeNo);
        java.util.List<Clip> part = Edits.partTakes("rec", 1000, 49000, 4800 + 20000, true, 4800);
        assertEquals(1, part.size());
        assertEquals(20000, part.get(0).length);
    }

    @Test public void takesStayAlignedAfterSplitAndSurviveSaving() throws Exception {
        long from = 10000, to = 58000, lat = 0;
        java.util.List<Clip> t = Edits.partTakes("rec", from, to, 3 * 48000, true, lat);
        Clip c = t.get(2);
        c.alts = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Clip.Alt a = new Clip.Alt();
            a.src = t.get(i).src; a.base = c.src; a.delta = t.get(i).srcStart - c.srcStart; a.no = t.get(i).takeNo;
            c.alts.add(a);
        }
        Track tr = new Track();
        tr.clips.add(c);
        java.util.List<Clip> right = Edits.splitAt(tr, 30000);
        Clip r = right.get(0);
        assertEquals(2, r.validAlts().size());
        Clip.Alt first = r.validAlts().get(0);
        assertEquals(1, first.no);
        r.useAlt(first);
        assertEquals(t.get(0).srcStart + (30000 - from), r.srcStart);
        assertEquals(1, r.takeNo);
        assertEquals(2, r.validAlts().size());
        // Back to take 3: exactly where it was.
        Clip.Alt three = null;
        for (Clip.Alt a : r.validAlts()) if (a.no == 3) three = a;
        r.useAlt(three);
        assertEquals(t.get(2).srcStart + (30000 - from), r.srcStart);
        Clip back = Clip.fromJson(r.toJson());
        assertEquals(2, back.validAlts().size());
        assertEquals(3, back.takeNo);
        Clip copy = r.copy();
        copy.alts.get(0).delta = 999;
        assertTrue(r.alts.get(0).delta != 999);
        // New audio rendered by an effect: the old takes do not belong to it any more.
        r.src = "processed";
        assertTrue(r.validAlts().isEmpty());
    }

    @Test public void beforeCutsUndoesAfterCuts() {
        java.util.List<long[]> cuts = java.util.Arrays.asList(new long[]{100, 200}, new long[]{500, 900});
        for (long p : new long[]{0, 50, 99, 250, 499, 950, 2000})
            assertEquals(p, Edits.beforeCuts(Edits.afterCuts(p, cuts), cuts));
    }

    @Test public void noiseSamplesAreRemembered() throws Exception {
        Project p = new Project();
        p.noiseProfile = new float[]{-50f, -60.25f};
        p.noiseMore.add(new float[]{-40f, -45.5f});
        Project q = Project.fromJson(p.toJson());
        assertEquals(-60.25f, q.noiseProfile[1], 0.01f);
        assertEquals(1, q.noiseMore.size());
        assertEquals(-45.5f, q.noiseMore.get(0)[1], 0.01f);
    }
}
