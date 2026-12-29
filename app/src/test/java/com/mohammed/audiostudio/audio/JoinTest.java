package com.mohammed.audiostudio.audio;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.dsp.PauseFinder;
import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.dsp.SfxSynth;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Edits;
import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;

import org.junit.Test;

import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class JoinTest {
    private static final int SR = Project.SAMPLE_RATE;

    private static Clip put(Sources s, Track t, float[] x, long at) throws Exception {
        String id = Ids.next();
        try (SourceWriter w = s.newWriter(id)) { w.write(x, 0, x.length); }
        Clip c = new Clip();
        c.id = Ids.next(); c.src = id; c.start = at; c.length = x.length;
        t.clips.add(c);
        return c;
    }

    /** Three "words" with one-second pauses. */
    private static float[] speech() {
        float[] x = new float[SR * 6];
        for (int w = 0; w < 3; w++) for (int i = 0; i < SR; i++)
            x[w * 2 * SR + i] = (float) (0.3 * Math.sin(2 * Math.PI * 200 * i / SR));
        return x;
    }

    @Test public void joinAfterSilenceSoundsTheSameAsThePieces() throws Exception {
        Sources s = new Sources(Files.createTempDirectory("join").toFile());
        Track t = new Track();
        t.id = "t";
        put(s, t, speech(), 0).gainDb = -3f;
        List<PauseFinder.Span> spans = FxRunner.measurePauses(t, 0, t.end(), s, Progress.NONE).find(-50f, 0.5, true);
        assertTrue(spans.size() >= 2);
        for (int i = spans.size() - 1; i >= 0; i--)
            Edits.rippleDeleteTrack(t, spans.get(i).start + SR / 10, spans.get(i).end - SR / 10);
        assertTrue(t.clips.size() >= 3);
        long end = t.end();
        float[] pieces = FxRunner.render(t, 0, (int) end, s);
        FxRunner.join(t, 0, end, s, Progress.NONE);
        assertEquals(1, t.clips.size());
        assertEquals(end, t.end());
        float[] one = FxRunner.render(t, 0, (int) end, s);
        assertArrayEquals(Arrays.copyOfRange(pieces, 200, pieces.length - 200), Arrays.copyOfRange(one, 200, one.length - 200), 1e-5f);
        s.shutdown();
    }

    @Test public void effectsDoNotTurnTheMusicDown() throws Exception {
        Sources s = new Sources(Files.createTempDirectory("duck").toFile());
        float[] tone = new float[SR];
        Arrays.fill(tone, 0.2f);
        Track music = new Track(), fx = new Track();
        music.id = "m"; fx.id = "f";
        music.duck = true;
        put(s, music, tone, 0);
        put(s, fx, tone, 0);
        float[] out = new float[SR];
        fx.sfx = true;
        new Mixer(s).renderMix(Arrays.asList(music, fx), 0, out, SR, null);
        assertEquals(0.4f, out[SR - 10], 1e-3f);
        fx.sfx = false;                      // a voice does
        new Mixer(s).renderMix(Arrays.asList(music, fx), 0, out, SR, null);
        assertTrue(out[SR - 10] < 0.3f);
        fx.sfx = true;                       // and effects are heard without any ducked track
        new Mixer(s).renderMix(Collections.singletonList(fx), 0, out, SR, null);
        assertEquals(0.2f, out[SR - 10], 1e-3f);
        s.shutdown();
    }

    @Test public void everyEffectIsCleanAndRepeatable() {
        for (SfxSynth.Sfx e : SfxSynth.ALL) {
            float[] x = SfxSynth.render(e.id, SR);
            assertEquals(e.id, Math.round(e.seconds * SR), x.length);
            assertEquals(e.id, Dsp.dbToGain(-3f), Dsp.peak(x), 1e-3f);
            assertTrue(e.id, Math.abs(x[0]) < 0.02f && Math.abs(x[x.length - 1]) < 0.02f);
            for (float v : x) assertTrue(e.id, !Float.isNaN(v));
            assertArrayEquals(e.id, x, SfxSynth.render(e.id, SR), 0f);
        }
    }
}
