package com.mohammed.audiostudio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.model.Project;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Waveform of a recording that can be zoomed (two fingers) and moved (one finger), with a small
 * strip of the whole recording above it. Two uses:
 * - mark one part, for example the noise sample: big handles sit outside the part, so they never
 *   cover each other however short it is; a tap puts the part somewhere else.
 * - show parts that will be cut: a tap on one keeps it, another tap cuts it again.
 */
public final class WavePicker extends View {
    public interface Listener { void onPicked(long a, long b); }

    public interface CutListener { void onToggle(int index); }

    private static final int SR = Project.SAMPLE_RATE;
    private static final int NONE = 0, START = 1, END = 2, BODY = 3, PAN = 4, PINCH = 5, STRIP = 6;
    private static final int GROUP = 16;
    private static final long MIN_PART = SR / 10;
    private static final double MIN_VIEW = SR * 0.6;

    private float[] fine, coarse;
    private int per = 1;
    private long total = 1;
    private long a = -1, b = -1;
    private List<long[]> others = new ArrayList<>();
    private List<long[]> cuts;
    private boolean[] cutOn;
    private long head = -1;
    /** The visible part, in samples. May start a little before 0 so the handles always fit. */
    private double from, len = 1;
    private boolean placed, fitPart;
    private String message = "جاري تحميل الموجة…";

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float dp;
    private final int slop;
    private Listener listener;
    private CutListener cutListener;

    private int mode = NONE;
    private float downX, lastX;
    private boolean moved;
    private long grab, partA, partB;
    private double pinchAt, pinchLen;
    private float pinchDist;

    public WavePicker(Context c) {
        super(c);
        dp = Theme.dpf(c, 1);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setContentDescription("موجة التسجيل. كبّرها بإصبعين وحركها بإصبع");
    }

    public void setListener(Listener l) { listener = l; }

    public void setCutListener(CutListener l) { cutListener = l; }

    // ------------------------------------------------------------------ data

    /** Peaks of every `samplesPerPeak` samples over [0, total) of the recording. */
    public void setData(float[] peaks, int samplesPerPeak, long totalSamples) {
        fine = peaks;
        per = Math.max(1, samplesPerPeak);
        total = Math.max(1, totalSamples);
        coarse = new float[(peaks.length + GROUP - 1) / GROUP];
        for (int i = 0; i < peaks.length; i++) coarse[i / GROUP] = Math.max(coarse[i / GROUP], peaks[i]);
        message = null;
        placed = false;
        invalidate();
    }

    public void setMessage(String m) { message = m; invalidate(); }

    /** Mark a part and show it at a comfortable size. */
    public void setRange(long start, long end) {
        a = Math.max(0, start);
        b = Math.min(total, end);
        showPart();
    }

    public long start() { return a; }

    public long end() { return b; }

    /** Parts that are already chosen besides the one being edited. */
    public void setOthers(List<long[]> parts) { others = parts; invalidate(); }

    public void setCuts(List<long[]> parts, boolean[] on) { cuts = parts; cutOn = on; invalidate(); }

    /** A line that follows the sound; -1 hides it. The view turns the page with it. */
    public void setHead(long at) {
        if (at == head) return;
        head = at;
        if (at >= 0 && mode == NONE && (at > from + len || at < from)) { from = at - len * 0.1; keepInside(); }
        invalidate();
    }

    // ------------------------------------------------------------------ view

    private double longest() { return total * (double) getWidth() / Math.max(1f, getWidth() - 2 * margin()); }

    /** Room at both ends of the recording for a handle. */
    private float margin() { return cuts != null ? 6 * dp : 34 * dp; }

    private void keepInside() {
        double max = Math.max(1, longest());
        len = Math.max(Math.min(MIN_VIEW, max), Math.min(max, len));
        double room = margin() * len / Math.max(1, getWidth());
        from = Math.max(-room, Math.min(total + room - len, from));
    }

    private void place() {
        if (placed || getWidth() == 0 || message != null) return;
        placed = true;
        if (fitPart && a >= 0) { fitPart = false; showPart(); } else showAll();
    }

    public void showAll() {
        len = longest();
        from = 0;
        keepInside();
        invalidate();
    }

    public void showPart() {
        if (getWidth() == 0 || message != null) { fitPart = true; return; }
        placed = true;
        if (a < 0) return;
        len = Math.max(MIN_VIEW, (b - a) / 0.4);
        from = (a + b) / 2.0 - len / 2;
        keepInside();
        invalidate();
    }

    /** Bring [start, end) into view with some sound around it. */
    public void show(long start, long end) {
        if (getWidth() == 0) return;
        len = Math.max(len > (end - start) * 8.0 ? (end - start) * 4.0 + 4 * SR : len, (end - start) * 1.6);
        from = (start + end) / 2.0 - len / 2;
        keepInside();
        invalidate();
    }

    /** factor > 1 looks closer. Zooms on the marked part when it is in view, else on the middle. */
    public void zoom(float factor) {
        double c = from + len / 2;
        if (a >= 0 && b > from && a < from + len) c = (Math.max(a, from) + Math.min(b, from + len)) / 2;
        double share = (c - from) / len;
        len /= factor;
        double max = longest();
        len = Math.max(Math.min(MIN_VIEW, max), Math.min(max, len));
        from = c - share * len;
        keepInside();
        invalidate();
    }

    public long visibleStart() { return Math.max(0, Math.min(total, Math.round(from))); }

    public boolean zoomedIn() { return len < longest() * 0.6; }

    /** Move one edge a tiny bit. */
    public void nudge(boolean startEdge, long by) {
        if (a < 0) return;
        if (startEdge) a = Math.max(0, Math.min(b - MIN_PART, a + by));
        else b = Math.min(total, Math.max(a + MIN_PART, b + by));
        long edge = startEdge ? a : b;
        if (edge < from || edge > from + len) { from = edge - len / 2; keepInside(); }
        invalidate();
    }

    private float xOf(double s) { return (float) ((s - from) / len * getWidth()); }

    private long at(float x) { return Math.max(0, Math.min(total, Math.round(from + x / Math.max(1, getWidth()) * len))); }

    // ------------------------------------------------------------------ drawing

    private float stripH() { return 26 * dp; }

    private float top() { return stripH() + 8 * dp; }

    private float bottom() { return getHeight() - 18 * dp; }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { if (w != ow && ow == 0) placed = false; }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), round = 12 * dp;
        place();
        p.setStyle(Paint.Style.FILL);
        p.setColor(Theme.SURFACE2);
        if (message != null) {
            r.set(0, 0, w, h);
            c.drawRoundRect(r, round, round, p);
            p.setColor(Theme.TEXT2);
            p.setTextSize(13 * dp);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(message, w / 2, h / 2, p);
            return;
        }
        drawStrip(c, w);
        float t = top(), bt = bottom();
        p.setColor(Theme.SURFACE2);
        r.set(0, t, w, bt);
        c.drawRoundRect(r, round, round, p);
        c.save();
        c.clipRect(0, t, w, h);
        for (int i = 0; i < others.size(); i++) drawOther(c, others.get(i), t, bt);
        if (cuts != null) for (int i = 0; i < cuts.size(); i++) if (cutOn[i]) block(c, cuts.get(i), t, bt, Theme.alpha(Theme.RED, 0.20f));
        if (a >= 0) block(c, new long[]{a, b}, t, bt, Theme.alpha(Theme.AMBER, 0.16f));
        drawWave(c, w, t, bt);
        if (cuts != null) for (int i = 0; i < cuts.size(); i++) drawCut(c, i, t, bt);
        drawRuler(c, w, bt);
        if (a >= 0) drawPart(c, t, bt);
        if (head >= 0) {
            p.setColor(Theme.TEXT);
            float x = xOf(head);
            c.drawRect(x - dp, t, x + dp, bt, p);
        }
        c.restore();
    }

    /** The whole recording, with a frame around what is visible below. */
    private void drawStrip(Canvas c, float w) {
        float h = stripH(), mid = h / 2;
        r.set(0, 0, w, h);
        p.setColor(Theme.SURFACE2);
        c.drawRoundRect(r, 8 * dp, 8 * dp, p);
        float step = 2 * dp;
        int n = (int) (w / step);
        for (int i = 0; i < n; i++) {
            float v = level(peak((double) i / n * total, (i + 1.0) / n * total)) * (mid - 3 * dp);
            p.setColor(Theme.alpha(Theme.ACCENT2, 0.55f));
            c.drawRect(i * step, mid - v, i * step + step * 0.6f, mid + v + 1, p);
        }
        if (cuts != null) for (int i = 0; i < cuts.size(); i++) if (cutOn[i]) mark(c, cuts.get(i), w, h, Theme.RED);
        for (long[] o : others) mark(c, o, w, h, Theme.alpha(Theme.AMBER, 0.5f));
        if (a >= 0) mark(c, new long[]{a, b}, w, h, Theme.AMBER);
        if (zoomedIn()) {
            float x1 = (float) (Math.max(0, from) / total * w), x2 = (float) (Math.min(total, from + len) / total * w);
            if (x2 - x1 < 14 * dp) { float m = (x1 + x2) / 2; x1 = m - 7 * dp; x2 = m + 7 * dp; }
            r.set(x1 + dp, dp, x2 - dp, h - dp);
            p.setColor(Theme.alpha(Theme.TEXT, 0.16f));
            c.drawRoundRect(r, 6 * dp, 6 * dp, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.6f * dp);
            p.setColor(Theme.TEXT);
            c.drawRoundRect(r, 6 * dp, 6 * dp, p);
            p.setStyle(Paint.Style.FILL);
        }
    }

    private void mark(Canvas c, long[] s, float w, float h, int color) {
        float x = (float) s[0] / total * w, x2 = Math.max(x + 1.5f * dp, (float) s[1] / total * w);
        p.setColor(color);
        c.drawRect(x, h - 5 * dp, x2, h - 2 * dp, p);
    }

    private void block(Canvas c, long[] s, float t, float bt, int color) {
        float x1 = xOf(s[0]), x2 = xOf(s[1]);
        if (x2 < 0 || x1 > getWidth()) return;
        p.setColor(color);
        c.drawRect(Math.max(0, x1), t, Math.min(getWidth(), x2), bt, p);
    }

    private void drawWave(Canvas c, float w, float t, float bt) {
        float mid = (t + bt) / 2, half = (bt - t) / 2 - 16 * dp;
        // Bars are tied to the sound and not to the screen, so they do not flicker while moving.
        double each = 3 * dp * len / w;
        long i = (long) Math.floor(Math.max(0, from) / each);
        int cut = 0;
        for (; ; i++) {
            double s = i * each;
            if (s >= total || s > from + len) break;
            float x = xOf(s), v = level(peak(s, s + each)) * half;
            double m = s + each / 2;
            int color = Theme.alpha(Theme.ACCENT2, 0.8f);
            if (a >= 0 && m >= a && m < b) color = Theme.AMBER;
            if (cuts != null) {
                while (cut < cuts.size() && cuts.get(cut)[1] <= m) cut++;
                if (cut < cuts.size() && m >= cuts.get(cut)[0] && cutOn[cut]) color = Theme.alpha(Theme.RED, 0.7f);
            }
            p.setColor(color);
            r.set(x, mid - v - dp * 0.6f, x + 2 * dp, mid + v + dp * 0.6f);
            c.drawRoundRect(r, dp, dp, p);
        }
    }

    /** A cut: solid line at both ends; a kept one is only outlined. */
    private void drawCut(Canvas c, int i, float t, float bt) {
        float x1 = xOf(cuts.get(i)[0]), x2 = xOf(cuts.get(i)[1]);
        if (x2 < 0 || x1 > getWidth() || x2 - x1 < 6 * dp) return;
        p.setColor(cutOn[i] ? Theme.RED : Theme.TEXT3);
        c.drawRect(x1, t, x1 + dp, bt, p);
        c.drawRect(x2 - dp, t, x2, bt, p);
        if (x2 - x1 < 22 * dp) return;
        float cx = Math.max(12 * dp, Math.min(getWidth() - 12 * dp, (x1 + x2) / 2)), cy = t + 13 * dp;
        p.setColor(cutOn[i] ? Theme.RED : Theme.STROKE);
        c.drawCircle(cx, cy, 8 * dp, p);
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        q.setColor(Theme.TEXT);
        Icons.draw(c, cutOn[i] ? Icons.CLOSE : Icons.PLUS, cx, cy, 11 * dp, q);
    }

    private void drawOther(Canvas c, long[] s, float t, float bt) {
        block(c, s, t, bt, Theme.alpha(Theme.AMBER, 0.08f));
        float x1 = xOf(s[0]), x2 = xOf(s[1]);
        p.setColor(Theme.alpha(Theme.AMBER, 0.45f));
        c.drawRect(x1, t, x1 + dp, bt, p);
        c.drawRect(x2 - dp, t, x2, bt, p);
    }

    /** The marked part with its handles outside the edges and its length on top. */
    private void drawPart(Canvas c, float t, float bt) {
        float x1 = xOf(a), x2 = xOf(b), mid = (t + bt) / 2, hw = 22 * dp, hh = 27 * dp;
        p.setColor(Theme.AMBER);
        c.drawRect(x1 - 2 * dp, t, x1, bt, p);
        c.drawRect(x2, t, x2 + 2 * dp, bt, p);
        for (int i = 0; i < 2; i++) {
            float l = i == 0 ? x1 - hw : x2;
            p.setColor(mode == (i == 0 ? START : END) ? Theme.TEXT : Theme.AMBER);
            r.set(l, mid - hh, l + hw, mid + hh);
            c.drawRoundRect(r, 8 * dp, 8 * dp, p);
            // Square on the side that touches the part.
            c.drawRect(i == 0 ? l + hw / 2 : l, mid - hh, i == 0 ? l + hw : l + hw / 2, mid + hh, p);
            p.setColor(Theme.BG);
            for (int k = -1; k <= 1; k += 2) {
                float gx = l + hw / 2 + k * 2.5f * dp;
                r.set(gx - 0.9f * dp, mid - 8 * dp, gx + 0.9f * dp, mid + 8 * dp);
                c.drawRoundRect(r, dp, dp, p);
            }
        }
        String s = String.format(Locale.US, "%.2f s", (b - a) / (double) SR);
        p.setTextSize(11.5f * dp);
        p.setTextAlign(Paint.Align.CENTER);
        float tw = p.measureText(s) / 2 + 6 * dp, cx = Math.max(tw, Math.min(getWidth() - tw, (x1 + x2) / 2));
        if (x2 < 0 || x1 > getWidth()) return;
        r.set(cx - tw, t + 3 * dp, cx + tw, t + 19 * dp);
        p.setColor(Theme.AMBER);
        c.drawRoundRect(r, 8 * dp, 8 * dp, p);
        p.setColor(Theme.BG);
        c.drawText(s, cx, t + 15 * dp, p);
    }

    private static final double[] STEPS = {0.1, 0.2, 0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 1200};

    private void drawRuler(Canvas c, float w, float bt) {
        double secs = len / SR, step = STEPS[STEPS.length - 1];
        for (double s : STEPS) if (s / secs * w >= 62 * dp) { step = s; break; }
        p.setTextSize(10.5f * dp);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(Theme.TEXT3);
        for (long i = (long) Math.ceil(Math.max(0, from) / SR / step); i * step * SR <= Math.min(total, from + len); i++) {
            float x = xOf(i * step * SR);
            c.drawRect(x - dp / 2, bt, x + dp / 2, bt + 4 * dp, p);
            if (x > 18 * dp && x < w - 18 * dp) c.drawText(Theme.time(Math.round(i * step * SR), SR, step < 1), x, bt + 15 * dp, p);
        }
    }

    private float peak(double s, double e) {
        if (fine == null) return 0;
        int i = (int) Math.max(0, Math.min(fine.length, s / per)), j = (int) Math.max(i + 1, Math.min(fine.length, Math.ceil(e / per)));
        float v = 0;
        while (i < j && i < fine.length) {
            if (i % GROUP == 0 && i + GROUP <= j) { v = Math.max(v, coarse[i / GROUP]); i += GROUP; }
            else v = Math.max(v, fine[i++]);
        }
        return v;
    }

    private static float level(float peak) {
        if (peak <= 1e-5f) return 0f;
        return (float) Math.max(0, Math.min(1, 1 + Dsp.gainToDb(peak) / 60f));
    }

    // ------------------------------------------------------------------ touch

    private int hit(float x, float y) {
        if (y < stripH() + 4 * dp) return STRIP;
        if (cuts != null || a < 0) return PAN;
        float x1 = xOf(a), x2 = xOf(b), in = Math.min(10 * dp, (x2 - x1) / 3), out = 40 * dp;
        if (x >= x1 - out && x <= x1 + in) return START;
        if (x >= x2 - in && x <= x2 + out) return END;
        return x > x1 && x < x2 ? BODY : PAN;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (message != null) return false;
        float x = e.getX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                downX = lastX = x;
                moved = false;
                mode = hit(x, e.getY());
                partA = a;
                partB = b;
                grab = Math.round(from + (double) x / getWidth() * len) - (mode == END ? b : a);
                if (mode == STRIP) moveStrip(x);
                invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (e.getPointerCount() == 2) {
                    // A second finger always zooms; undo what the first one started to drag.
                    if (mode == START || mode == END || mode == BODY) { a = partA; b = partB; }
                    mode = PINCH;
                    moved = true;
                    pinchDist = Math.max(20 * dp, Math.abs(e.getX(0) - e.getX(1)));
                    pinchLen = len;
                    pinchAt = from + (e.getX(0) + e.getX(1)) / 2 / getWidth() * len;
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mode == PINCH) {
                    if (e.getPointerCount() < 2) return true;
                    float d = Math.max(20 * dp, Math.abs(e.getX(0) - e.getX(1)));
                    double max = longest();
                    len = Math.max(Math.min(MIN_VIEW, max), Math.min(max, pinchLen * pinchDist / d));
                    from = pinchAt - (e.getX(0) + e.getX(1)) / 2 / getWidth() * len;
                    keepInside();
                } else drag(x);
                invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (mode == PINCH && e.getPointerCount() == 2) {
                    mode = PAN;
                    lastX = e.getX(1 - e.getActionIndex());
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                removeCallbacks(edgeScroll);
                boolean tap = !moved && e.getActionMasked() == MotionEvent.ACTION_UP;
                int was = mode;
                mode = NONE;
                if (tap && was == PAN) tapped(x);
                else if (moved && (was == START || was == END || was == BODY) && listener != null) listener.onPicked(a, b);
                invalidate();
                return true;
            }
            default:
                return true;
        }
    }

    private void drag(float x) {
        if (!moved) {
            if (mode != STRIP && Math.abs(x - downX) < slop) return;
            moved = true;
            lastX = x;
        }
        if (mode == STRIP) moveStrip(x);
        else if (mode == PAN) { from -= (x - lastX) / getWidth() * len; keepInside(); }
        else if (mode != NONE) {
            movePart(x);
            removeCallbacks(edgeScroll);
            if (nearEdge(x) != 0) postOnAnimation(edgeScroll);
        }
        lastX = x;
    }

    private void moveStrip(float x) {
        from = (double) x / Math.max(1, getWidth()) * total - len / 2;
        keepInside();
    }

    private void movePart(float x) {
        long s = Math.round(from + (double) x / getWidth() * len) - grab;
        if (mode == START) a = Math.max(0, Math.min(b - Math.min(MIN_PART, b - partA), s));
        else if (mode == END) b = Math.min(total, Math.max(a + Math.min(MIN_PART, partB - a), s));
        else if (mode == BODY) {
            long n = partB - partA;
            a = Math.max(0, Math.min(total - n, s));
            b = a + n;
        }
    }

    private int nearEdge(float x) { return x < 26 * dp ? -1 : x > getWidth() - 26 * dp ? 1 : 0; }

    /** Holding a handle at the side of the screen keeps the wave moving under it. */
    private final Runnable edgeScroll = new Runnable() {
        @Override public void run() {
            int dir = nearEdge(lastX);
            if (dir == 0 || mode != START && mode != END && mode != BODY) return;
            from += dir * len * 0.012;
            keepInside();
            movePart(lastX);
            invalidate();
            postOnAnimation(this);
        }
    };

    private void tapped(float x) {
        long s = at(x);
        if (cuts != null) {
            // The nearest cut under the finger, with some room for short ones.
            int best = -1;
            float near = 16 * dp;
            for (int i = 0; i < cuts.size(); i++) {
                float x1 = xOf(cuts.get(i)[0]), x2 = xOf(cuts.get(i)[1]);
                float d = x < x1 ? x1 - x : x > x2 ? x - x2 : 0;
                if (d < near) { near = d; best = i; if (d == 0) break; }
            }
            if (best < 0) return;
            // Too small to be sure which one was meant: look closer first.
            if (xOf(cuts.get(best)[1]) - xOf(cuts.get(best)[0]) < 9 * dp) show(cuts.get(best)[0], cuts.get(best)[1]);
            else if (cutListener != null) cutListener.onToggle(best);
            return;
        }
        long n = a >= 0 ? b - a : Math.max(SR / 2, Math.min(SR * 3L / 2, Math.round(len * 0.2)));
        n = Math.min(n, total);
        a = Math.max(0, Math.min(total - n, s - n / 2));
        b = a + n;
        if (listener != null) listener.onPicked(a, b);
    }
}
