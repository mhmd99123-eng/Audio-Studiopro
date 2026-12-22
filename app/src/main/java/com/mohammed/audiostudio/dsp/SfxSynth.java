package com.mohammed.audiostudio.dsp;

import java.util.Random;

/**
 * Sound effects made entirely in code: nothing to license and nothing added to the app size.
 * Every effect is always the same for the same id, and peaks at -3 dBFS.
 */
public final class SfxSynth {
    /** One effect of the library. */
    public static final class Sfx {
        public final String id, name;
        /** 0 transitions, 1 hits, 2 alerts, 3 things, 4 atmosphere. */
        public final int group;
        public final float seconds;
        /** Suggested level next to a voice. */
        public final float gainDb;

        Sfx(String id, String name, int group, float seconds, float gainDb) {
            this.id = id; this.name = name; this.group = group; this.seconds = seconds; this.gainDb = gainDb;
        }
    }

    public static final String[] GROUPS = {"انتقالات", "ضربات", "تنبيهات", "أشياء", "أجواء"};

    public static final Sfx[] ALL = {
            new Sfx("whoosh", "ووش سريع", 0, 0.55f, -8),
            new Sfx("whoosh_long", "ووش طويل", 0, 1.3f, -8),
            new Sfx("swish", "سويش خفيف", 0, 0.28f, -10),
            new Sfx("riser", "تصاعد تشويق", 0, 3.0f, -10),
            new Sfx("reverse", "سحبة عكسية", 0, 1.5f, -9),
            new Sfx("glitch", "تقطيع رقمي", 0, 0.6f, -12),
            new Sfx("boom", "ضربة سينمائية", 1, 3.0f, -5),
            new Sfx("hit", "ضربة قوية", 1, 1.0f, -6),
            new Sfx("subdrop", "نزول عميق", 1, 2.0f, -6),
            new Sfx("thud", "ارتطام", 1, 0.5f, -6),
            new Sfx("snap", "طقّة إصبع", 1, 0.3f, -9),
            new Sfx("pop", "بوب", 2, 0.16f, -9),
            new Sfx("ding", "رنّة", 2, 1.8f, -12),
            new Sfx("notify", "إشعار", 2, 0.9f, -12),
            new Sfx("correct", "إجابة صح", 2, 1.0f, -12),
            new Sfx("wrong", "إجابة خطأ", 2, 0.7f, -13),
            new Sfx("idea", "فكرة ✨", 2, 1.8f, -12),
            new Sfx("game", "نقطة لعبة", 2, 0.5f, -14),
            new Sfx("click", "كليك ماوس", 3, 0.14f, -10),
            new Sfx("keyboard", "كتابة كيبورد", 3, 2.4f, -12),
            new Sfx("shutter", "كاميرا", 3, 0.4f, -9),
            new Sfx("clock", "دقات ساعة", 3, 4.0f, -12),
            new Sfx("heart", "نبض قلب", 3, 3.6f, -5),
            new Sfx("beep", "بيب تشفير", 3, 1.0f, -14),
            new Sfx("rain", "مطر", 4, 12f, -18),
            new Sfx("wind", "ريح", 4, 12f, -16),
            new Sfx("radio", "تشويش راديو", 4, 3.0f, -18),
            new Sfx("mystery", "غموض", 4, 12f, -14)};

    private SfxSynth() {}

    public static Sfx find(String id) {
        for (Sfx s : ALL) if (s.id.equals(id)) return s;
        return null;
    }

    public static float[] render(String id, int sr) {
        Sfx s = find(id);
        if (s == null) return new float[0];
        SfxSynth g = new SfxSynth(sr, Math.round(s.seconds * sr), id.hashCode() * 31L + 7);
        g.make(id);
        return g.finish(s.group == 4 ? 0.8f : 0.004f, s.group == 4 ? 1.2f : Math.min(0.08f, s.seconds * 0.2f));
    }

    // ------------------------------------------------------------------ building blocks

    private int sr;
    private float[] out;
    private Random rnd;

    private SfxSynth(int sr, int n, long seed) {
        this.sr = sr;
        out = new float[n];
        rnd = new Random(seed);
    }

    private interface Curve { double at(double t); }

    private double len() { return out.length / (double) sr; }

    private float noise() { return rnd.nextFloat() * 2f - 1f; }

    /** White noise through a filter whose frequency moves. kind: 0 low-pass, 1 band-pass, 2 high-pass. */
    private void noiseSweep(double from, double dur, int kind, double q, Curve hz, Curve amp) {
        int a = (int) (from * sr), n = (int) (dur * sr);
        double ic1 = 0, ic2 = 0, k = 1 / q;
        for (int i = 0; i < n && a + i < out.length; i++) {
            double t = i / (double) sr;
            double f = Math.max(20, Math.min(sr * 0.45, hz.at(t)));
            double g = Math.tan(Math.PI * f / sr);
            double a1 = 1 / (1 + g * (g + k)), a2 = g * a1, a3 = g * a2;
            double v0 = noise(), v3 = v0 - ic2;
            double v1 = a1 * ic1 + a2 * v3, v2 = ic2 + a2 * ic1 + a3 * v3;
            ic1 = 2 * v1 - ic1;
            ic2 = 2 * v2 - ic2;
            double y = kind == 0 ? v2 : kind == 1 ? v1 * k : v0 - k * v1 - v2;
            if (a + i >= 0) out[a + i] += (float) (y * amp.at(t));
        }
    }

    /** A sine whose pitch and level move. */
    private void tone(double from, double dur, Curve hz, Curve amp) {
        int a = (int) (from * sr), n = (int) (dur * sr);
        double ph = 0;
        for (int i = 0; i < n && a + i < out.length; i++) {
            double t = i / (double) sr;
            ph += 2 * Math.PI * hz.at(t) / sr;
            // 1 ms edges so a tone never starts or ends with a click
            double edge = Math.min(1, Math.min(t, dur - t) / 0.001);
            out[a + i] += (float) (Math.sin(ph) * amp.at(t) * edge);
        }
    }

    /** A struck bell: partials that ring out at their own speed. */
    private void bell(double from, double hz, double amp, double ring, double[] ratios, double[] levels) {
        double dur = Math.min(ring * 5, len() - from);
        for (int i = 0; i < ratios.length; i++) {
            final double f = hz * ratios[i], l = amp * levels[i], d = ring / (0.6 + 0.4 * ratios[i]);
            if (f > sr * 0.42) continue;
            tone(from, dur, t -> f, t -> l * Math.exp(-t / d));
        }
    }

    private static final double[] GLASS_R = {1, 2.0, 3.01, 4.2, 5.4}, GLASS_L = {1, 0.42, 0.22, 0.12, 0.06};
    private static final double[] SOFT_R = {1, 2, 3}, SOFT_L = {1, 0.25, 0.08};

    /** A short mechanical tick: a burst of noise with a small body resonance. */
    private void tick(double from, double amp, double bodyHz, double bright, double decay) {
        noiseSweep(from, decay * 7, 1, 1.4, t -> bright, t -> amp * Math.exp(-t / decay));
        tone(from, decay * 9, t -> bodyHz, t -> amp * 0.45 * Math.exp(-t / (decay * 1.6)));
    }

    private void saturate(double drive) {
        double k = Math.tanh(drive);
        for (int i = 0; i < out.length; i++) out[i] = (float) (Math.tanh(out[i] * drive) / k);
    }

    private void normalise() {
        float p = Dsp.peak(out);
        if (p > 1e-6f) Dsp.gain(out, 1f / p);
    }

    private void reverb(float size, float mix) {
        normalise();
        out = BlockFx.runArray(new Space.Reverb(sr, size, mix), out, Progress.NONE);
    }

    private void reverse() {
        for (int i = 0, j = out.length - 1; i < j; i++, j--) { float v = out[i]; out[i] = out[j]; out[j] = v; }
    }

    private float[] finish(float fadeIn, float fadeOut) {
        // No rumble below hearing and no DC.
        double r = 1 - 2 * Math.PI * 22 / sr, x1 = 0, y1 = 0;
        for (int i = 0; i < out.length; i++) {
            double x = out[i], y = x - x1 + r * y1;
            x1 = x; y1 = y;
            out[i] = (float) y;
        }
        int a = Math.max(1, Math.round(fadeIn * sr)), b = Math.max(1, Math.round(fadeOut * sr));
        for (int i = 0; i < a && i < out.length; i++) out[i] *= Dsp.fadeCurve((float) i / a);
        for (int i = 0; i < b && i < out.length; i++) out[out.length - 1 - i] *= Dsp.fadeCurve((float) i / b);
        Dsp.normalizePeak(out, -3f);
        return out;
    }

    /** Rises then falls, with its highest point at `peak` (0..1 of the length). */
    private static double hump(double x, double peak, double sharp) {
        if (x <= 0 || x >= 1) return 0;
        double v = x < peak ? x / peak : (1 - x) / (1 - peak);
        return Math.pow(Math.sin(v * Math.PI / 2), sharp);
    }

    // ------------------------------------------------------------------ the effects

    private void make(String id) {
        final double L = len();
        switch (id) {
            case "whoosh":
            case "whoosh_long": {
                boolean slow = id.endsWith("long");
                double pk = slow ? 0.55 : 0.42;
                noiseSweep(0, L, 1, slow ? 1.1 : 0.9, t -> 260 + 3200 * hump(t / L, pk, 1.6), t -> hump(t / L, pk, 2.2));
                noiseSweep(0, L, 1, 2.2, t -> 140 + 900 * hump(t / L, pk, 1.4), t -> 0.9 * hump(t / L, pk, 2.6));
                noiseSweep(0, L, 2, 0.7, t -> 6000, t -> 0.10 * hump(t / L, pk + 0.05, 4));
                break;
            }
            case "swish":
                noiseSweep(0, L, 1, 1.3, t -> 1800 + 5200 * (t / L), t -> hump(t / L, 0.4, 2));
                break;
            case "riser": {
                noiseSweep(0, L, 1, 1.6, t -> 300 * Math.pow(24, t / L), t -> 0.9 * Math.pow(t / L, 2.2));
                for (int k = 0; k < 3; k++) {
                    final double det = 1 + (k - 1) * 0.003;
                    tone(0, L, t -> 110 * det * Math.pow(4, t / L), t -> 0.20 * Math.pow(t / L, 1.6));
                    tone(0, L, t -> 220 * det * Math.pow(4, t / L), t -> 0.10 * Math.pow(t / L, 1.8)
                            * (0.7 + 0.3 * Math.sin(2 * Math.PI * (4 + 10 * t / L) * t)));
                }
                break;
            }
            case "reverse": {
                noiseSweep(0, L, 2, 0.7, t -> 2600, t -> Math.exp(-t / 0.35));
                double[] f = {421, 587, 845, 1187, 1733, 2411};
                for (double h : f) tone(0, L, t -> h, t -> 0.10 * Math.exp(-t / 0.4));
                reverb(0.6f, 0.35f);
                reverse();
                break;
            }
            case "glitch": {
                double at = 0;
                while (at < L - 0.05) {
                    final double d = 0.012 + rnd.nextDouble() * 0.05, h = 180 * Math.pow(2, rnd.nextInt(5)) * (1 + rnd.nextDouble());
                    final double am = 0.4 + 0.6 * rnd.nextDouble();
                    int kind = rnd.nextInt(3);
                    if (kind == 0) noiseSweep(at, d, 1, 1.0, t -> h * 6, t -> am);
                    else tone(at, d, t -> h, t -> am * (Math.sin(2 * Math.PI * h * 1.5 * t) > 0 ? 1 : 0.2));
                    at += d + rnd.nextDouble() * 0.03;
                }
                for (int i = 0; i < out.length; i++) out[i] = Math.round(out[i] * 10) / 10f; // crushed bits
                break;
            }
            case "boom":
                tone(0, L, t -> 38 + 70 * Math.exp(-t / 0.05), t -> Math.exp(-t / 0.75));
                tone(0, L, t -> 76 + 90 * Math.exp(-t / 0.04), t -> 0.4 * Math.exp(-t / 0.35));
                noiseSweep(0, 0.9, 0, 0.8, t -> 180 + 2600 * Math.exp(-t / 0.05), t -> 0.9 * Math.exp(-t / 0.13));
                saturate(1.8);
                reverb(0.85f, 0.28f);
                break;
            case "hit":
                tone(0, L, t -> 58 + 150 * Math.exp(-t / 0.025), t -> Math.exp(-t / 0.18));
                noiseSweep(0, 0.4, 0, 0.8, t -> 400 + 6000 * Math.exp(-t / 0.03), t -> Math.exp(-t / 0.05));
                saturate(2.2);
                reverb(0.45f, 0.28f);
                break;
            case "subdrop":
                tone(0, L, t -> 34 + 110 * Math.exp(-t / 0.55), t -> Math.min(1, t / 0.02) * Math.exp(-t / 0.9));
                tone(0, L, t -> 2 * (34 + 110 * Math.exp(-t / 0.55)), t -> 0.25 * Math.min(1, t / 0.02) * Math.exp(-t / 0.6));
                saturate(1.6);
                break;
            case "thud":
                tone(0, L, t -> 70 + 60 * Math.exp(-t / 0.02), t -> Math.exp(-t / 0.075));
                noiseSweep(0, 0.2, 0, 0.7, t -> 900, t -> 0.8 * Math.exp(-t / 0.022));
                saturate(1.5);
                break;
            case "snap":
                noiseSweep(0, 0.05, 1, 1.8, t -> 2300, t -> 1.0 * Math.exp(-t / 0.004));
                noiseSweep(0.011, 0.12, 1, 2.6, t -> 1700, t -> 1.4 * Math.exp(-t / 0.011));
                tone(0.011, 0.08, t -> 1450, t -> 0.25 * Math.exp(-t / 0.009));
                reverb(0.2f, 0.18f);
                break;
            case "pop":
                tone(0, 0.12, t -> 380 + 900 * Math.pow(t / 0.12, 0.7), t -> Math.min(1, t / 0.004) * Math.exp(-t / 0.028));
                break;
            case "ding":
                bell(0, 1568, 1, 0.45, GLASS_R, GLASS_L);
                break;
            case "notify":
                bell(0, 880, 0.9, 0.16, SOFT_R, SOFT_L);
                bell(0.13, 1318.5, 1, 0.22, SOFT_R, SOFT_L);
                break;
            case "correct":
                bell(0, 784, 0.8, 0.14, SOFT_R, SOFT_L);
                bell(0.10, 988, 0.85, 0.14, SOFT_R, SOFT_L);
                bell(0.20, 1175, 1, 0.26, SOFT_R, SOFT_L);
                break;
            case "wrong":
                for (int k = 0; k < 2; k++) {
                    final double f = k == 0 ? 196 : 155.6;
                    for (int h = 1; h <= 9; h += 2) {
                        final int hh = h;
                        tone(k * 0.24, k == 0 ? 0.2 : 0.42, t -> f * hh, t -> 0.8 / hh * Math.exp(-t / 0.5));
                    }
                }
                break;
            case "idea": {
                double[] notes = {1047, 1319, 1568, 2093, 2637, 3136};
                for (int i = 0; i < notes.length; i++) bell(i * 0.065, notes[i], 0.75 - 0.05 * i, 0.32, GLASS_R, GLASS_L);
                reverb(0.6f, 0.3f);
                break;
            }
            case "game":
                for (int k = 0; k < 3; k++) {
                    final double f = new double[]{587.3, 880, 1174.7}[k];
                    for (int h = 1; h <= 7; h += 2) {
                        final int hh = h;
                        tone(k * 0.075, k == 2 ? 0.32 : 0.075, t -> f * hh, t -> 0.7 / hh * Math.exp(-t / 0.13));
                    }
                }
                break;
            case "click":
                tick(0.002, 1.0, 1900, 3800, 0.0022);
                tick(0.075, 0.6, 2300, 4400, 0.0018);
                break;
            case "keyboard": {
                double at = 0.01;
                while (at < L - 0.12) {
                    double v = 0.55 + 0.45 * rnd.nextDouble();
                    boolean space = rnd.nextInt(6) == 0;
                    tick(at, v, space ? 240 : 420 + rnd.nextInt(160), space ? 1500 : 2400 + rnd.nextInt(1500), space ? 0.007 : 0.0042);
                    tick(at + 0.055 + rnd.nextDouble() * 0.02, v * 0.35, 700, 3600, 0.0025);
                    at += 0.085 + rnd.nextDouble() * 0.11 + (space ? 0.08 : 0);
                }
                reverb(0.1f, 0.12f);
                break;
            }
            case "shutter":
                tick(0.002, 0.8, 900, 3000, 0.004);
                noiseSweep(0.02, 0.09, 1, 1.0, t -> 2600, t -> 0.35 * hump(t / 0.09, 0.5, 1));
                tick(0.115, 1.0, 620, 2400, 0.007);
                noiseSweep(0.13, 0.15, 1, 1.4, t -> 1800, t -> 0.18 * Math.exp(-t / 0.04));
                break;
            case "clock":
                for (int k = 0; k * 0.5 < L - 0.2; k++) {
                    boolean tock = k % 2 == 1;
                    tick(0.02 + k * 0.5, tock ? 0.75 : 1, tock ? 1150 : 1500, tock ? 2300 : 3100, 0.006);
                }
                reverb(0.25f, 0.2f);
                break;
            case "heart":
                for (int k = 0; k * 0.9 < L - 0.5; k++) {
                    double at = 0.03 + k * 0.9;
                    tone(at, 0.28, t -> 48 + 34 * Math.exp(-t / 0.03), t -> Math.min(1, t / 0.008) * Math.exp(-t / 0.07));
                    tone(at + 0.24, 0.26, t -> 56 + 34 * Math.exp(-t / 0.03), t -> 0.7 * Math.min(1, t / 0.008) * Math.exp(-t / 0.055));
                }
                saturate(2.4); // adds harmonics so it is heard on a phone speaker
                break;
            case "beep":
                tone(0, L, t -> 1000, t -> 1);
                break;
            case "rain": {
                noiseSweep(0, L, 2, 0.6, t -> 1400, t -> 0.30 + 0.03 * Math.sin(2 * Math.PI * t / 5));
                noiseSweep(0, L, 1, 0.6, t -> 600, t -> 0.25);
                int drops = (int) (L * 55);
                for (int i = 0; i < drops; i++) {
                    final double am = 0.10 + 0.5 * Math.pow(rnd.nextDouble(), 3), h = 1500 + rnd.nextInt(5000);
                    tone(rnd.nextDouble() * (L - 0.03), 0.02, t -> h * (1 + 6 * t), t -> am * Math.exp(-t / 0.0035));
                }
                break;
            }
            case "wind":
                noiseSweep(0, L, 1, 2.4, t -> 420 + 210 * Math.sin(2 * Math.PI * t / 6.1) + 90 * Math.sin(2 * Math.PI * t / 2.3),
                        t -> 0.75 + 0.35 * Math.sin(2 * Math.PI * t / 4.7));
                noiseSweep(0, L, 0, 0.8, t -> 260, t -> 0.5 + 0.2 * Math.sin(2 * Math.PI * t / 7.3));
                noiseSweep(0, L, 1, 9, t -> 900 + 260 * Math.sin(2 * Math.PI * t / 5.3), t -> 0.25 + 0.25 * Math.sin(2 * Math.PI * t / 3.9));
                break;
            case "radio":
                noiseSweep(0, L, 1, 0.6, t -> 2100, t -> 0.5 + 0.2 * Math.sin(2 * Math.PI * 0.7 * t));
                for (int i = 0; i < L * 14; i++) tick(rnd.nextDouble() * (L - 0.05), 0.4 + rnd.nextDouble() * 1.2, 1200, 2600, 0.0015);
                tone(0, L, t -> 1500 + 700 * Math.sin(2 * Math.PI * 0.23 * t), t -> 0.05);
                break;
            case "mystery": {
                double[] f = {73.4, 110, 146.8, 174.6, 220, 293.7};
                for (int i = 0; i < f.length; i++) {
                    final double h = f[i], sp = 0.05 + 0.03 * i, ph = i * 1.3;
                    for (int k = 0; k < 2; k++) {
                        final double det = 1 + (k == 0 ? -0.0025 : 0.0025);
                        tone(0, L, t -> h * det, t -> 0.5 / Math.sqrt(h / 73.4) * (0.6 + 0.4 * Math.sin(2 * Math.PI * sp * t + ph)));
                    }
                }
                noiseSweep(0, L, 1, 3, t -> 500 + 260 * Math.sin(2 * Math.PI * t / 9), t -> 0.10);
                reverb(0.95f, 0.5f);
                break;
            }
            default:
                break;
        }
    }
}
