package com.mohammed.audiostudio.dsp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Arabic rhythms (iqa'at) played on a darbuka drawn entirely in code, with an optional riq and
 * hand claps. Nothing is stored in the app: a beat is a pattern and a few numbers, and the sound
 * is made when it is needed, so a hundred rhythms cost no more space than one.
 *
 * <p>Patterns use the usual darbuka notation, one character per sixteenth (four per count):
 * D dum, T tek, K ka, S slap; lower case is the same stroke played lightly; anything else is a
 * rest. The basic patterns follow Jas's Middle Eastern Rhythms FAQ (khafif.com/rhy) and the
 * University of Alberta durub chart.
 */
public final class ArabicRhythms {
    private ArabicRhythms() {}

    public static final class Rhythm {
        public final String id, name, meter, about;
        /** Counts per cycle and the usual tempo in counts per minute. */
        public final int counts;
        public final float bpm;
        /** [0] basic, [1] (optional) with ornaments, played on the last cycle of each phrase. */
        public final String[] patterns;
        /** Hand claps belong to the style (Gulf): on by default. */
        public final boolean claps;

        Rhythm(String id, String name, String meter, int counts, float bpm, boolean claps, String about, String... patterns) {
            this.id = id; this.name = name; this.meter = meter; this.counts = counts; this.bpm = bpm;
            this.claps = claps; this.about = about; this.patterns = patterns;
        }
    }

    public static final List<Rhythm> ALL;

    static {
        List<Rhythm> a = new ArrayList<>();
        a.add(new Rhythm("maqsum", "مقسوم", "4/4", 4, 100, false, "أشهر إيقاع في الأغاني العربية",
                "D-T---T-D---T---", "D-T-k-T-D-k-T-k-"));
        a.add(new Rhythm("baladi", "بلدي (مصمودي صغير)", "4/4", 4, 92, false, "أثقل من المقسوم، دمّين ورا بعض",
                "D-D---T-D---T---", "D-D-k-T-D-k-T-k-"));
        a.add(new Rhythm("saidi", "صعيدي", "4/4", 4, 108, false, "صعيدي، فيه دمّين في النص",
                "D-T---D-D---T---", "D-T-k-D-D-k-T-k-"));
        a.add(new Rhythm("wahda", "وحدة", "4/4", 4, 80, false, "بسيط وهادي، للأغاني البطيئة",
                "D-----T-----T---", "D-tktkT-tktkT-k-"));
        a.add(new Rhythm("malfuf", "ملفوف", "2/4", 2, 125, false, "سريع ودوّار (3+3+2)",
                "D--T--T-", "DkkTkkTk"));
        a.add(new Rhythm("ayoub", "أيوب", "2/4", 2, 112, false, "ثقيل ومتكرر، يستخدم في الزار والفلكلور",
                "D--kD-T-", "DktkDtkt"));
        a.add(new Rhythm("fallahi", "فلاحي", "2/4", 2, 120, false, "مقسوم سريع بإحساس ريفي",
                "Dk-kD-k-", "DtktDktk"));
        a.add(new Rhythm("fox", "فوكس", "2/4", 2, 104, false, "خفيف وبسيط",
                "D---T-K-", "D-k-T-K-"));
        a.add(new Rhythm("karachi", "كراتشي", "2/4", 2, 104, false, "يبدأ بتك بدل الدم",
                "T--kT-D-", "TktkT-D-"));
        a.add(new Rhythm("khaleeji", "خليجي (سعودي)", "2/4", 2, 100, true, "إيقاع الخليج (3+3+2) مع تصفيق",
                "D--D--T-", "D-kD-kTk"));
        a.add(new Rhythm("zaffa", "زفة", "4/4", 4, 100, false, "إيقاع الأعراس المصري",
                "D-tkt-t-D-t-t---", "D-tkt-t-D-t-t-tt"));
        a.add(new Rhythm("sombati", "سنباطي", "4/4", 4, 84, false, "طربي هادي",
                "D--T--T-D---T---", "D-kT-kT-D-kkT-tk"));
        a.add(new Rhythm("masmoudi", "مصمودي كبير", "8/4", 8, 92, false, "دورة طويلة من ثمان ضربات",
                "D---D-------T---D-------T---T---", "D---D---tktkT-tkD-tktkt-TktkT-tk"));
        a.add(new Rhythm("chiftetelli", "شفتتلي", "8/4", 8, 92, false, "بطيء، يستخدم مع التقاسيم",
                "D-----T-----T---D---D---T-------", "D-tkt-T-tkD-T-tkD---D---Tktkt---"));
        a.add(new Rhythm("dawr_hindi", "دور هندي", "7/8", 7, 190, false, "سبعة، للموشحات",
                "D---T---T---D-------T-------", "D---T-k-T-k-D---t-k-T---t-k-"));
        a.add(new Rhythm("jurjina", "جورجينا", "10/8", 5, 132, false, "عشرة، للموشحات والفلكلور",
                "D---T-k---D---T-----", "D-k-T-k-k-D-k-T-tk--"));
        a.add(new Rhythm("samai_thaqil", "سماعي ثقيل", "10/8", 10, 150, false, "عشرة، لقوالب السماعي",
                "D-------T---k-------D---D---T-------T---", "D---t-k-T-k-S---t-k-D---D---S---t-k-T-k-"));
        ALL = Collections.unmodifiableList(a);
    }

    public static Rhythm byId(String id) {
        for (Rhythm r : ALL) if (r.id.equals(id)) return r;
        return null;
    }

    /** Cycles in one loop: at least about 8 seconds, in whole phrases of 4 (2 for long cycles). */
    public static int cycles(Rhythm r, float bpm) {
        double cycleSec = r.counts * 60.0 / bpm;
        int group = r.counts >= 7 ? 2 : 4;
        int n = group;
        while (n * cycleSec < 7.5) n += group;
        return n;
    }

    /** Samples in one loop at this tempo (always a whole number of sixteenths). */
    public static int loopLength(Rhythm r, float bpm, int sr) {
        return (int) Math.round(cycles(r, bpm) * r.counts * 4 * (60.0 / bpm / 4) * sr);
    }

    // ------------------------------------------------------------------ rendering

    /**
     * One seamless loop: the end flows straight into the start (ringing hits wrap around).
     */
    public static float[] render(Rhythm r, float bpm, boolean riq, boolean claps, int sr) {
        int cyc = cycles(r, bpm);
        int steps = r.counts * 4;
        double stepLen = 60.0 / bpm / 4 * sr;
        int len = loopLength(r, bpm, sr);
        float[] out = new float[len];
        Random rnd = new Random(r.id.hashCode() * 31L + Math.round(bpm));
        Voices v = new Voices(sr);
        int group = r.counts >= 7 ? 2 : 4;
        for (int c = 0; c < cyc; c++) {
            boolean fill = r.patterns.length > 1 && (c % group == group - 1);
            String p = fill ? r.patterns[1] : r.patterns[0];
            for (int s = 0; s < steps; s++) {
                double at = (c * steps + s) * stepLen;
                char ch = s < p.length() ? p.charAt(s) : '-';
                boolean strong = s % 4 == 0;
                // Human feel: a few ms early or late, never the same loudness twice.
                int jitter = (int) Math.round(rnd.nextGaussian() * 0.0035 * sr);
                float vel = (float) (0.9 + 0.1 * rnd.nextGaussian());
                int pos = (int) Math.round(at) + jitter;
                switch (ch) {
                    case 'D': add(out, v.dumV(rnd), pos, 1.00f * vel); break;
                    case 'd': add(out, v.dumV(rnd), pos, 0.60f * vel); break;
                    case 'T': add(out, v.tekV(rnd), pos, (strong ? 0.66f : 0.58f) * vel); break;
                    case 't': add(out, v.tekV(rnd), pos, 0.34f * vel); break;
                    case 'K': add(out, v.kaV(rnd), pos, 0.48f * vel); break;
                    case 'k': add(out, v.kaV(rnd), pos, 0.28f * vel); break;
                    case 'S': case 's': add(out, v.slap(rnd), pos, (ch == 'S' ? 0.8f : 0.5f) * vel); break;
                    default: break;
                }
                if (riq && s % 2 == 0) {
                    boolean hit = ch != '-' && ch != '_' && ch != '.';
                    float rv = hit ? (Character.isUpperCase(ch) ? 0.30f : 0.22f) : (strong ? 0.18f : 0.12f);
                    add(out, v.riqV(rnd), pos + (int) Math.round(rnd.nextGaussian() * 0.002 * sr), rv * vel);
                }
                if (claps && (ch == 'D' || ch == 'T')) {
                    for (int k = 0; k < 3; k++)
                        add(out, v.clapV(rnd), pos + (int) Math.round(rnd.nextGaussian() * 0.006 * sr), 0.30f);
                }
            }
        }
        // A small room, made seamless by running the loop twice and keeping the second turn.
        float[] two = new float[len * 2];
        System.arraycopy(out, 0, two, 0, len);
        System.arraycopy(out, 0, two, len, len);
        float[] wet = BlockFx.runArray(new Space.Reverb(sr, 0.28f, 0.14f), two, Progress.NONE);
        System.arraycopy(wet, len, out, 0, len);
        float peak = Dsp.peak(out);
        if (peak > 1e-6f) Dsp.gain(out, 0.8f / peak);
        return out;
    }

    /** Add a hit; its tail wraps to the start of the loop. */
    private static void add(float[] out, float[] hit, int pos, float gain) {
        int n = out.length;
        for (int i = 0; i < hit.length; i++) out[Math.floorMod(pos + i, n)] += hit[i] * gain;
    }

    /** The drum sounds, each made with a little random difference so no two hits are equal. */
    static final class Voices {
        private final int sr;
        private static final int VARIANTS = 6;
        private final float[][][] pool = new float[5][][];
        private final int[] last = new int[5];

        Voices(int sr) { this.sr = sr; }

        /** One of a few ready variants of a sound, never the same one twice in a row. */
        private float[] pick(int kind, Random r, java.util.function.Function<Random, float[]> make) {
            if (pool[kind] == null) {
                pool[kind] = new float[VARIANTS][];
                Random g = new Random(1234 + kind * 77L);
                for (int i = 0; i < VARIANTS; i++) pool[kind][i] = make.apply(g);
            }
            int i = r.nextInt(VARIANTS - 1);
            if (i >= last[kind]) i++;
            last[kind] = i;
            return pool[kind][i];
        }

        float[] dumV(Random r) { return pick(0, r, this::dum); }
        float[] tekV(Random r) { return pick(1, r, g -> tek(g, false)); }
        float[] kaV(Random r) { return pick(2, r, g -> tek(g, true)); }
        float[] riqV(Random r) { return pick(3, r, this::riq); }
        float[] clapV(Random r) { return pick(4, r, this::clap); }

        /** Low open stroke in the centre: a deep body tone plus the drum head's modes. */
        float[] dum(Random r) {
            int n = (int) (0.65 * sr);
            float[] y = new float[n];
            double f0 = 92 * (1 + 0.015 * r.nextGaussian());
            double[] ratio = {1, 1.59, 2.14, 2.30, 2.65, 2.92, 3.16, 3.50};
            double[] amp = {1, 0.42, 0.30, 0.16, 0.20, 0.12, 0.10, 0.06};
            double[] dec = {0.34, 0.13, 0.10, 0.08, 0.07, 0.055, 0.045, 0.035};
            for (int m = 0; m < ratio.length; m++) {
                double ph = r.nextDouble() * 0.3, a = amp[m] * (1 + 0.1 * r.nextGaussian());
                for (int i = 0; i < n; i++) {
                    double t = (double) i / sr;
                    double f = f0 * ratio[m] * (1 + 0.30 * Math.exp(-t / 0.014));
                    ph += 2 * Math.PI * f / sr;
                    y[i] += (float) (a * Math.exp(-t / dec[m]) * Math.sin(ph));
                }
            }
            // The hand on the skin.
            float[] nz = noise(r, (int) (0.012 * sr), 0.004);
            nz = Biquad.run(nz, Biquad.lowpassK(sr, 1800, 0.7));
            for (int i = 0; i < nz.length; i++) y[i] += nz[i] * 0.45f;
            soften(y, 0.0008);
            return y;
        }

        /** Sharp stroke on the rim; ka (other hand) is a little duller and lighter. */
        float[] tek(Random r, boolean ka) {
            int n = (int) (0.22 * sr);
            float[] y = new float[n];
            double s = (ka ? 0.96 : 1.0) * (1 + 0.012 * r.nextGaussian());
            double[] f = {640, 1030, 1480, 2050, 2700, 3480, 4400, 5600};
            double[] amp = {0.30, 0.50, 0.62, 0.55, 0.45, 0.32, 0.22, 0.14};
            double[] dec = {0.060, 0.070, 0.062, 0.052, 0.042, 0.034, 0.026, 0.018};
            for (int m = 0; m < f.length; m++) {
                double ph = r.nextDouble() * Math.PI * 2, w = 2 * Math.PI * f[m] * s / sr;
                double a = amp[m] * (ka && m > 4 ? 0.65 : 1) * (1 + 0.12 * r.nextGaussian());
                for (int i = 0; i < n; i++) y[i] += (float) (a * Math.exp(-(double) i / sr / dec[m]) * Math.sin(ph + w * i));
            }
            float[] nz = noise(r, (int) (0.010 * sr), ka ? 0.0025 : 0.0018);
            nz = Biquad.run(nz, Biquad.highpass(sr, ka ? 1800 : 2400, 0.7));
            for (int i = 0; i < nz.length; i++) y[i] += nz[i] * (ka ? 0.9f : 1.3f);
            soften(y, 0.0004);
            return y;
        }

        /** Accented closed stroke: a dum that is stopped quickly, with a slap of the hand. */
        float[] slap(Random r) {
            float[] d = dum(r);
            int n = (int) (0.2 * sr);
            float[] y = new float[n];
            for (int i = 0; i < n; i++) y[i] = (float) (d[i] * Math.exp(-(double) i / sr / 0.05));
            float[] nz = noise(r, (int) (0.03 * sr), 0.008);
            nz = Biquad.run(nz, Biquad.peaking(sr, 1800, 0.8, 9));
            for (int i = 0; i < nz.length; i++) y[i] += nz[i] * 0.5f;
            return y;
        }

        /** The riq's brass jingles: many short metallic partials, a few jingles hitting just apart. */
        float[] riq(Random r) {
            int n = (int) (0.18 * sr);
            float[] y = new float[n];
            int[] bursts = {0, (int) (0.004 * sr + r.nextInt(sr / 1000)), (int) (0.010 * sr + r.nextInt(sr / 600))};
            for (int m = 0; m < 24; m++) {
                double hz = 3500 * Math.pow(4, r.nextDouble());          // 3.5 to 14 kHz
                double w = 2 * Math.PI * hz / sr, ph = r.nextDouble() * 6.28;
                double dec = 0.03 + 0.08 * r.nextDouble(), a = r.nextDouble();
                for (int i = 0; i < n; i++) {
                    double e = 0;
                    for (int k = 0; k < bursts.length; k++)
                        if (i >= bursts[k]) e += (k == 0 ? 1 : 0.55) * Math.exp(-(double) (i - bursts[k]) / sr / dec);
                    y[i] += (float) (a * e * Math.sin(ph + w * i)) * 0.09f;
                }
            }
            float[] nz = new float[n];
            for (int k = 0; k < bursts.length; k++)
                for (int i = bursts[k]; i < n; i++) nz[i] += (float) (r.nextGaussian() * 0.5 * Math.exp(-(double) (i - bursts[k]) / sr / 0.045));
            nz = Biquad.run(Biquad.run(nz, Biquad.highpass(sr, 4500, 0.7)), Biquad.lowpassK(sr, 12000, 0.7));
            for (int i = 0; i < n; i++) y[i] += nz[i] * 0.7f;
            soften(y, 0.0003);
            return y;
        }

        /** One person's hand clap: a few quick bursts and a short tail. */
        float[] clap(Random r) {
            int n = (int) (0.16 * sr);
            float[] raw = new float[n];
            int[] at = {0, (int) (0.009 * sr), (int) (0.017 * sr), (int) (0.026 * sr)};
            for (int k = 0; k < at.length; k++) {
                boolean last = k == at.length - 1;
                double dec = last ? 0.045 : 0.0035;
                for (int i = at[k]; i < n; i++)
                    raw[i] += (float) (r.nextGaussian() * Math.exp(-(double) (i - at[k]) / sr / dec) * (last ? 0.8 : 1));
            }
            double c = 1100 + 500 * r.nextDouble();
            float[] y = Biquad.run(Biquad.run(raw, Biquad.highpass(sr, c * 0.7, 0.8)), Biquad.lowpassK(sr, c * 2.2, 0.8));
            float pk = Dsp.peak(y);
            if (pk > 0) Dsp.gain(y, 0.9f / pk);
            return y;
        }

        private float[] noise(Random r, int n, double dec) {
            float[] y = new float[n];
            for (int i = 0; i < n; i++) y[i] = (float) (r.nextGaussian() * 0.5 * Math.exp(-(double) i / sr / dec));
            return y;
        }

        /** Very short fade in, so a hit never starts with a click. */
        private void soften(float[] y, double sec) {
            int k = Math.max(1, (int) (sec * sr));
            for (int i = 0; i < Math.min(k, y.length); i++) y[i] *= (float) i / k;
        }
    }
}
