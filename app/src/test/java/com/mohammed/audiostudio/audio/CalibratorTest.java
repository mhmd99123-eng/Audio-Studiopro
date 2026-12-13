package com.mohammed.audiostudio.audio;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class CalibratorTest {
    @Test public void findsDelayOfClicks() throws Exception {
        int sr = 48000, delay = 7200; // 150 ms
        float[] rec = new float[sr * 6];
        java.util.Random r = new java.util.Random(3);
        for (int i = 0; i < rec.length; i++) rec[i] = (float) (r.nextGaussian() * 0.002);
        for (int c = 0; c < 8; c++) {
            int at = sr / 2 + c * sr / 2 + delay;
            for (int i = 0; i < 400; i++) rec[at + i] += (float) (0.3 * Math.sin(2 * Math.PI * 1500 * i / sr) * Math.exp(-i / 200.0));
        }
        assertEquals(150f, Calibrator.analyse(rec), 2f);
    }
}
