package com.mohammed.audiostudio.audio;

import android.content.Context;
import android.media.MediaRecorder;

import com.mohammed.audiostudio.dsp.Biquad;
import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Measures the delay between what the app plays and what the mic records, the same way a real
 * take over a beat happens: play clicks through the speaker while recording, then find them.
 */
public final class Calibrator {
    private static final int SR = Project.SAMPLE_RATE;
    private static final int CLICKS = 8;
    private static final int FIRST = SR / 2, EVERY = SR / 2;

    private Calibrator() {}

    /** @return delay in milliseconds */
    public static float measure(Context ctx, Progress progress) throws Exception {
        File dir = new File(ctx.getCacheDir(), "calibration");
        deleteAll(dir);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        Sources s = new Sources(dir);
        try {
            int len = FIRST + EVERY * CLICKS + SR;
            float[] clicks = new float[len];
            int burst = SR * 8 / 1000;
            for (int c = 0; c < CLICKS; c++) {
                int at = FIRST + c * EVERY;
                for (int i = 0; i < burst; i++) {
                    double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / burst);
                    clicks[at + i] = (float) (0.9 * w * Math.sin(2 * Math.PI * 1500 * i / SR));
                }
            }
            try (SourceWriter w = s.newWriter("clicks")) { w.write(clicks, 0, len); }

            Project p = new Project();
            Track ct = p.addTrack("clicks");
            ct.id = "clicks";
            Clip c = new Clip();
            c.id = "c"; c.src = "clicks"; c.start = 0; c.length = len;
            ct.clips.add(c);
            Track rt = p.addTrack("rec");
            rt.id = "rec";

            AudioEngine e = new AudioEngine(s);
            e.projectChanged(p);
            if (!e.record(rt, 0, MediaRecorder.AudioSource.MIC, null, true, 0))
                throw new Exception("ما قدرت أفتح المايك");
            long total = len;
            long t0 = System.currentTimeMillis();
            while (System.currentTimeMillis() - t0 < total * 1000L / SR) {
                Thread.sleep(50);
                if (!progress.update((System.currentTimeMillis() - t0) / (total * 1000f / SR) * 0.95f)) {
                    e.stop();
                    throw new Progress.Cancelled();
                }
            }
            AudioEngine.Take take = e.stop();
            e.release();
            if (take == null) throw new Exception("ما انسجل شي");
            float[] rec = new float[(int) take.length];
            s.read(take.sourceId, 0, rec, 0, rec.length);
            progress.update(1f);
            return analyse(rec);
        } finally {
            s.shutdown();
            deleteAll(dir);
        }
    }

    /** Find each click in the recording and return the median delay in ms. */
    static float analyse(float[] rec) throws Exception {
        float[] hp = Biquad.run(rec, Biquad.highpass(SR, 900, 0.707));
        float[] a = new float[hp.length];
        for (int i = 0; i < hp.length; i++) a[i] = Math.abs(hp[i]);
        float[] sorted = a.clone();
        Arrays.sort(sorted);
        float floor = sorted[sorted.length / 2];
        List<Integer> delays = new ArrayList<>();
        int maxDelay = SR * 450 / 1000;
        for (int c = 0; c < CLICKS; c++) {
            int at = FIRST + c * EVERY;
            int lo = Math.max(0, at - SR / 50), hi = Math.min(a.length, at + maxDelay);
            float pk = 0;
            for (int i = lo; i < hi; i++) pk = Math.max(pk, a[i]);
            if (pk < floor * 12) continue; // click not heard
            float thr = Math.max(pk * 0.3f, floor * 8);
            for (int i = lo; i < hi; i++) if (a[i] > thr) { delays.add(i - at); break; }
        }
        if (delays.size() < 5) throw new Exception("ما سمعت النقرات كفاية. ارفع صوت الجوال، وفك السماعة، وجرّب في مكان هادي.");
        java.util.Collections.sort(delays);
        int med = delays.get(delays.size() / 2);
        int spread = delays.get(delays.size() * 3 / 4) - delays.get(delays.size() / 4);
        if (spread > SR * 15 / 1000) throw new Exception("القياس ما كان ثابت. جرّب مرة ثانية في مكان أهدى.");
        return med * 1000f / SR;
    }

    private static void deleteAll(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteAll(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
