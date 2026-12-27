package com.mohammed.audiostudio.dsp;

import java.util.Arrays;

/**
 * Pitch correction for singing. The pitch is tracked, every sung note is matched to the closest
 * note of the chosen scale, and the voice is moved there with pitch-synchronous grains, so the
 * timbre (formants) stays the singer's own.
 *
 * <p>Scales are written in cents, not piano keys, so maqamat with quarter tones (rast, bayati,
 * saba) are corrected to their real notes instead of being pulled to the nearest piano key.
 */
public final class AutoTune implements OfflineFx {

    public static final class Scale {
        public final String name;
        /** Notes above the tonic, in cents. */
        public final int[] cents;

        Scale(String name, int... cents) { this.name = name; this.cents = cents; }

        public boolean quarterTones() {
            for (int c : cents) if (c % 100 != 0) return true;
            return false;
        }
    }

    public static final Scale[] SCALES = {
            new Scale("كل النغمات", 0, 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000, 1100),
            new Scale("عجم (ماجور)", 0, 200, 400, 500, 700, 900, 1100),
            // Both sevenths: nahawand goes up with one and comes down with the other.
            new Scale("نهاوند (ماينور)", 0, 200, 300, 500, 700, 800, 1000, 1100),
            new Scale("كرد", 0, 100, 300, 500, 700, 800, 1000),
            new Scale("حجاز", 0, 100, 400, 500, 700, 800, 1000),
            new Scale("بيات", 0, 150, 300, 500, 700, 800, 1000),
            new Scale("رست", 0, 200, 350, 500, 700, 900, 1050),
            new Scale("صبا", 0, 150, 300, 400, 700, 800, 1000)};

    public static final String[] NOTES = {"دو", "دو♯", "ري", "مي♭", "مي", "فا", "فا♯", "صول", "لا♭", "لا", "سي♭", "سي"};

    /** Name of a note given in cents above C. */
    public static String noteName(int cents) {
        int c = Math.floorMod(cents, 1200);
        if (c % 100 == 0) return NOTES[c / 100];
        String up = NOTES[(c / 100 + 1) % 12];
        return up.length() < 3 || up.equals("صول") ? up + " نص بيمول" : NOTES[c / 100] + " نص دييز";
    }

    /** All notes of a scale, for showing to the user. */
    public static String notes(int scale, int root) {
        StringBuilder b = new StringBuilder();
        for (int c : SCALES[scale].cents) b.append(b.length() > 0 ? "، " : "").append(noteName(root * 100 + c));
        return b.toString();
    }

    public static final class Params {
        /** Index in SCALES. */
        public int scale;
        /** Tonic, 0 = C. */
        public int root;
        /** Tuning of the music compared with A = 440 Hz, in cents. */
        public float cents;
        /** How much of the error is taken away, 0..1. */
        public float strength = 0.85f;
        /** 0 = snaps to the note at once (robot), 1 = keeps vibrato and slides (natural). */
        public float natural = 0.7f;

        public Params copy() {
            Params p = new Params();
            p.scale = scale; p.root = root; p.cents = cents; p.strength = strength; p.natural = natural;
            return p;
        }
    }

    /** Frames per second of the pitch curve. */
    static final int FPS = 200;
    private static final float F_LOW = 65f, F_HIGH = 1000f;

    private final int sr;
    private final Params p;

    public AutoTune(int sr, Params params) {
        this.sr = sr;
        this.p = params.copy();
    }

    @Override public double ratio() { return 1.0; }

    /** Long sung notes have no pause: look further for a breath, so no note is cut in two. */
    @Override public double searchSec() { return 6; }

    @Override
    public float[] process(float[] in, double startSec) {
        float[] out = in.clone();
        if (in.length < sr / 20 || p.strength <= 0f) return out;
        int hop = sr / FPS;
        float[] f0 = pitch(in, sr);
        Pitch.Marks marks = Pitch.marks(in, sr, f0, hop);
        double[] pos = refine(in, marks);
        double[] semis = semitones(f0);
        for (int a = 0; a < f0.length; ) {
            if (f0[a] == 0) { a++; continue; }
            int b = a;
            while (b < f0.length && f0[b] > 0) b++;
            if (b - a >= FPS * 6 / 100) shiftRun(in, out, marks, pos, a, b, semis, correction(semis, a, b), hop);
            a = b;
        }
        return out;
    }

    // ------------------------------------------------------------------ pitch

    /** Pitch curve of a singing voice at FPS frames per second (0 = no pitch). */
    static float[] pitch(float[] x, int sr) {
        // First find the singer's range, then look only there: that avoids octave mistakes.
        float[] rough = Pitch.track(x, sr, sr / 50, F_LOW, F_HIGH);
        float[] v = new float[rough.length];
        int n = 0;
        for (float f : rough) if (f > 0) v[n++] = f;
        if (n < 3) return new float[x.length / (sr / FPS) + 1];
        Arrays.sort(v, 0, n);
        float mid = v[n / 2];
        float[] f0 = Pitch.track(x, sr, sr / FPS, Math.max(F_LOW, mid / 2.6f), Math.min(F_HIGH, mid * 2.6f));
        // Close short holes inside a note (creaky or breathy moments).
        for (int i = 1; i < f0.length; i++) {
            if (f0[i] > 0 || f0[i - 1] == 0) continue;
            int j = i;
            while (j < f0.length && f0[j] == 0) j++;
            if (j < f0.length && j - i <= FPS * 3 / 100 && Math.abs(12 * log2(f0[j] / f0[i - 1])) < 2) {
                double a = Math.log(f0[i - 1]), d = (Math.log(f0[j]) - a) / (j - i + 1);
                for (int k = i; k < j; k++) f0[k] = (float) Math.exp(a + d * (k - i + 1));
            }
            i = j;
        }
        return f0;
    }

    private static double log2(double v) { return Math.log(v) / Math.log(2); }

    /** MIDI note numbers with fractions; NaN without pitch. C is a multiple of 12. */
    private static double[] semitones(float[] f0) {
        double[] s = new double[f0.length];
        for (int i = 0; i < s.length; i++) s[i] = f0[i] > 0 ? 69 + 12 * log2(f0[i] / 440.0) : Double.NaN;
        return s;
    }

    // ------------------------------------------------------------------ choosing notes

    /**
     * Semitones to move each frame of the run [a, b). The path through the scale is found for the
     * whole run at once, where changing note has a price, so vibrato does not flip between notes.
     */
    double[] correction(double[] semis, int a, int b) {
        int n = b - a;
        double lo = 1e9, hi = -1e9;
        for (int i = a; i < b; i++) { lo = Math.min(lo, semis[i]); hi = Math.max(hi, semis[i]); }
        double[] deg = new double[256];
        boolean[] neutral = new boolean[256];
        int m = 0;
        int[] sc = SCALES[p.scale].cents;
        double base = p.root + p.cents / 100.0;
        for (int oct = (int) Math.floor((lo - 3 - base) / 12); m < 240 && base + 12 * oct <= hi + 3; oct++)
            for (int c : sc) {
                double d = base + 12 * oct + c / 100.0;
                if (d < lo - 3 || d > hi + 3 || m >= 240) continue;
                neutral[m] = c % 100 != 0;
                deg[m++] = d;
            }
        double[] e = new double[n];
        if (m == 0) return e;
        final double change = 4 * FPS / 200.0;
        double[] cost = new double[m];
        short[][] from = new short[n][m];
        for (int i = 0; i < n; i++) {
            int best = 0;
            for (int k = 1; k < m; k++) if (cost[k] < cost[best]) best = k;
            double jump = cost[best] + (i == 0 ? 0 : change);
            for (int k = 0; k < m; k++) {
                from[i][k] = (short) k;
                if (jump < cost[k]) { cost[k] = jump; from[i][k] = (short) best; }
            }
            for (int k = 0; k < m; k++) {
                double d = semis[a + i] - deg[k];
                cost[k] += Math.min(4, d * d);
            }
        }
        int k = 0;
        for (int j = 1; j < m; j++) if (cost[j] < cost[k]) k = j;
        for (int i = n - 1; i >= 0; i--) {
            double d = deg[k] - semis[a + i];
            // Quarter tones are not at exactly 50 cents in real singing: leave the singer some room.
            if (neutral[k]) {
                double room = 0.2 * p.natural;
                d = Math.signum(d) * Math.max(0, Math.abs(d) - room);
            }
            e[i] = d;
            k = from[i][k];
        }
        smooth(e, semis, a);
        for (int i = 0; i < n; i++) e[i] = Math.max(-3, Math.min(3, e[i] * p.strength));
        return e;
    }

    /**
     * Average the correction over time. What stays is the error of the note as a whole; vibrato
     * and ornaments pass through. Frames where the voice slides count less, they belong to no note.
     */
    private void smooth(double[] e, double[] semis, int a) {
        double sigma = p.natural * 0.1 * FPS;
        if (sigma < 0.5) return;
        int n = e.length, r = (int) Math.ceil(3 * sigma), d = Math.max(1, FPS / 50);
        double[] w = new double[n], g = new double[r + 1], o = new double[n];
        for (int i = 0; i < n; i++) {
            int p0 = Math.max(0, i - d), p1 = Math.min(n - 1, i + d);
            double slope = Math.abs(semis[a + p1] - semis[a + p0]) / Math.max(1, p1 - p0) * FPS; // semitones per second
            w[i] = 1 / (1 + slope * slope / 225.0);
        }
        for (int i = 0; i <= r; i++) g[i] = Math.exp(-0.5 * i * i / (sigma * sigma));
        for (int i = 0; i < n; i++) {
            double s = 0, ws = 0;
            for (int j = Math.max(0, i - r); j <= Math.min(n - 1, i + r); j++) {
                double q = w[j] * g[Math.abs(i - j)];
                s += q * e[j];
                ws += q;
            }
            o[i] = s / ws;
        }
        System.arraycopy(o, 0, e, 0, n);
    }

    // ------------------------------------------------------------------ moving the voice

    /** Pitch marks between samples: whole samples would add roughness to high notes. */
    private double[] refine(float[] x, Pitch.Marks m) {
        float[] lp = Pitch.lowpass(x, sr, 900f);
        double[] pos = new double[m.n];
        for (int i = 0; i < m.n; i++) {
            int k = m.pos[i];
            pos[i] = k;
            if (!m.voiced[i] || k < 1 || k + 1 >= x.length) continue;
            double l = lp[k - 1], c = lp[k], r = lp[k + 1], den = l - 2 * c + r;
            if (c >= l && c >= r && den < -1e-12) pos[i] = k + Math.max(-0.5, Math.min(0.5, 0.5 * (l - r) / den));
        }
        return pos;
    }

    private void shiftRun(float[] x, float[] out, Pitch.Marks marks, double[] pos, int a, int b,
                          double[] semis, double[] corr, int hop) {
        double most = 0;
        for (double c : corr) most = Math.max(most, Math.abs(c));
        if (most < 0.03) return; // already in tune: do not touch it
        int s = a * hop, e = Math.min(x.length, (b - 1) * hop);
        int m0 = 0;
        while (m0 < marks.n && (pos[m0] < s || !marks.voiced[m0])) m0++;
        int m1 = m0;
        while (m1 < marks.n && pos[m1] < e && marks.voiced[m1]) m1++;
        if (m1 - m0 < 4) return;
        int from = (int) Math.floor(pos[m0]), to = Math.min(x.length, (int) Math.ceil(pos[m1 - 1]));
        int len = to - from;
        float[] y = new float[len], w = new float[len];
        double hard = Math.max(0, 1 - p.natural / 0.3) * p.strength;
        double ts = pos[m0];
        int i = m0;
        while (ts < to) {
            while (i + 1 < m1 && Math.abs(pos[i + 1] - ts) <= Math.abs(pos[i] - ts)) i++;
            double pl = i > m0 ? pos[i] - pos[i - 1] : pos[i + 1] - pos[i];
            double pr = i + 1 < m1 ? pos[i + 1] - pos[i] : pl;
            grain(x, pos[i], y, w, ts - from, pl, pr);
            double t = ts / hop - a;
            int j = Math.max(0, Math.min(corr.length - 1, (int) t));
            int j1 = Math.min(corr.length - 1, j + 1);
            double u = Math.max(0, Math.min(1, t - j));
            double c = corr[j] + (corr[j1] - corr[j]) * u;
            double step = pr / Math.pow(2, c / 12);
            if (hard > 0) {
                // Robot sound: the exact pitch of the note, without the small wobble of the voice.
                double note = semis[a + j] + (semis[a + j1] - semis[a + j]) * u + c;
                step += hard * (sr / (440 * Math.pow(2, (note - 69) / 12)) - step);
            }
            ts += Math.max(8, step);
        }
        // Fade between the original and the moved voice over the first and last period.
        int fi = (int) Math.max(16, pos[m0 + 1] - pos[m0]), fo = (int) Math.max(16, pos[m1 - 1] - pos[m1 - 2]);
        for (int k = 0; k < len; k++) {
            float v = w[k] > 0.4f ? y[k] / w[k] : y[k];
            float mix = Math.min(1f, Math.min((k + 0.5f) / fi, (len - k - 0.5f) / fo));
            out[from + k] += (v - x[from + k]) * mix;
        }
    }

    /** Add one grain around `at` in x to y, centred at `to`. Both may lie between samples. */
    private static void grain(float[] x, double at, float[] y, float[] w, double to, double pl, double pr) {
        int k0 = Math.max(0, (int) Math.ceil(to - pl)), k1 = Math.min(y.length - 1, (int) Math.floor(to + pr));
        double shift = at - to;
        int whole = (int) Math.floor(shift);
        int ph = (int) Math.round((shift - whole) * PHASES);
        if (ph == PHASES) { ph = 0; whole++; }
        float[] h = SINC[ph];
        for (int k = k0; k <= k1; k++) {
            double d = k - to;
            float g = (float) (0.5 + 0.5 * Math.cos(Math.PI * d / (d < 0 ? pl : pr)));
            int s = k + whole;
            float v = 0;
            if (ph == 0) v = s >= 0 && s < x.length ? x[s] : 0;
            else for (int j = 0; j < TAPS; j++) {
                int q = s + j - TAPS / 2 + 1;
                if (q >= 0 && q < x.length) v += h[j] * x[q];
            }
            y[k] += v * g;
            w[k] += g;
        }
    }

    private static final int TAPS = 16, PHASES = 128;
    private static final float[][] SINC = new float[PHASES][TAPS];
    static {
        for (int f = 0; f < PHASES; f++) {
            double sum = 0;
            double[] h = new double[TAPS];
            for (int j = 0; j < TAPS; j++) {
                double t = j - TAPS / 2 + 1 - (double) f / PHASES;
                double win = Math.cos(Math.PI * t / (TAPS + 1));
                h[j] = (Math.abs(t) < 1e-9 ? 1 : Math.sin(Math.PI * t) / (Math.PI * t)) * win * win;
                sum += h[j];
            }
            for (int j = 0; j < TAPS; j++) SINC[f][j] = (float) (h[j] / sum);
        }
    }

    // ------------------------------------------------------------------ finding the scale

    public static final class Found {
        public int scale, root;
        /** How far the singing sits from A = 440 Hz tuning, in cents. */
        public int cents;
        /** False when another scale fits almost as well. */
        public boolean sure;
    }

    /** Guess the maqam and the tonic from the singing itself. Null when there is too little of it. */
    public static Found detect(float[] x, int sr) {
        double[] s = semitones(pitch(x, sr));
        final int bins = 240; // 5 cents each
        double[] hist = new double[bins];
        double total = 0;
        int d = FPS / 25;
        double last = Double.NaN;
        for (int i = d; i + d < s.length; i++) {
            if (Double.isNaN(s[i - d]) || Double.isNaN(s[i]) || Double.isNaN(s[i + d])) continue;
            if (Math.abs(s[i + d] - s[i - d]) > 0.5) continue; // sliding
            double pc = s[i] - 12 * Math.floor(s[i] / 12);
            hist[(int) Math.round(pc * 20) % bins]++;
            total++;
        }
        if (total < 2 * FPS) return null;
        // The note the singing rests on at the end: the last 0.25 s that holds still.
        int need = FPS / 4;
        for (int i = s.length - 1; i >= need && Double.isNaN(last); i--) {
            double lo = 1e9, hi = -1e9, sum = 0;
            for (int j = i - need; j < i; j++) {
                if (Double.isNaN(s[j])) { lo = -1e9; break; }
                lo = Math.min(lo, s[j]); hi = Math.max(hi, s[j]); sum += s[j];
            }
            if (hi - lo < 1.2) last = sum / need;
        }
        // near[b] = how much singing lies close to note b
        double[] near = new double[bins];
        double width = 0;
        for (int k = -24; k <= 24; k++) width += Math.exp(-sq(k * 5 / 28.0));
        for (int b = 0; b < bins; b++)
            for (int k = -24; k <= 24; k++) near[b] += hist[Math.floorMod(b + k, bins)] / total * Math.exp(-sq(k * 5 / 28.0));
        Found best = null;
        double bestScore = -1e9, second = -1e9;
        double[] scores = new double[SCALES.length * 12];
        for (int sc = 1; sc < SCALES.length; sc++) {
            int[] c = SCALES[sc].cents;
            double chance = c.length * width / bins;
            for (int root = 0; root < 12; root++) {
                double top = -1e9;
                int at = 0;
                for (int off = -40; off <= 40; off += 5) {
                    double fit = 0;
                    for (int v : c) fit += near[Math.floorMod((root * 100 + v + off) / 5, bins)];
                    double score = (fit - chance) / (1 - chance) - Math.abs(off) * 0.002;
                    score += 0.12 * near[Math.floorMod((root * 100 + off) / 5, bins)];
                    if (!Double.isNaN(last)) {
                        double t = last - root - off / 100.0;
                        t -= 12 * Math.round(t / 12);
                        score += 0.08 * Math.exp(-sq(t / 0.3));
                    }
                    if (SCALES[sc].quarterTones()) score -= 0.02; // only when it is clearly there
                    if (score > top) { top = score; at = off; }
                }
                scores[sc * 12 + root] = top;
                if (top > bestScore) {
                    bestScore = top;
                    best = new Found();
                    best.scale = sc; best.root = root; best.cents = at;
                }
            }
        }
        for (int sc = 1; sc < SCALES.length; sc++)
            for (int root = 0; root < 12; root++)
                if (!sameNotes(sc, root, best.scale, best.root)) second = Math.max(second, scores[sc * 12 + root]);
        best.sure = bestScore > 0.2 && bestScore - second > 0.035;
        return best;
    }

    private static boolean sameNotes(int s1, int r1, int s2, int r2) {
        return mask(s1, r1).equals(mask(s2, r2));
    }

    private static java.util.BitSet mask(int s, int r) {
        java.util.BitSet m = new java.util.BitSet(24);
        for (int c : SCALES[s].cents) m.set(Math.floorMod(r * 2 + c / 50, 24));
        return m;
    }

    private static double sq(double v) { return v * v; }
}
