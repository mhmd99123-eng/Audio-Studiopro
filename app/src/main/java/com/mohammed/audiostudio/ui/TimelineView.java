package com.mohammed.audiostudio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.OverScroller;

import com.mohammed.audiostudio.audio.AudioEngine;
import com.mohammed.audiostudio.audio.SourceWriter;
import com.mohammed.audiostudio.audio.Sources;
import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Edits;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;

/**
 * Multi-track timeline. The playhead stays in the middle and the sound moves under it. The track
 * that was tapped is tall and has the tools; the others shrink to thin lines. A strip on top
 * shows the whole project and jumps anywhere in it.
 */
public final class TimelineView extends View {

    public interface Host {
        Project project();
        Sources sources();
        AudioEngine engine();
        /** The user moved the playhead. */
        void onSeek(long pos);
        /** Clip, track or range selection changed. */
        void onSelectionChanged();
        /** Called right before the project is changed by a gesture (save undo). */
        void beforeEdit();
        /** Called after the project was changed. recordHistory=false for mixer-only changes. */
        void afterEdit(boolean structural);
        void onAddTrack();
        void onTrackMenu(int trackIndex);
        void onMarkerTap(com.mohammed.audiostudio.model.Marker m);
        /** The playhead is being dragged. */
        void onScrub(long pos);
        void onScrubEnd();
    }

    private enum Mode { NONE, SCRUB, VSCROLL, MAP, MOVE, TRIM_L, TRIM_R, SELECT, SEL_A, SEL_B, ZOOM, SELECT_START, REORDER }

    private final Host host;
    private final int sr = Project.SAMPLE_RATE;
    private final float d;           // one dp in pixels
    private final float mapTop, mapH, rulerTop, rulerH, lanesTop, labelH, thinH, gapH, addH, edgeZone, snapPx, touchSlop;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wave = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaler;
    private final OverScroller scroller;

    // View state
    private double shown;            // the moment under the playhead, moving smoothly
    private double viewStart;        // samples at the left edge (negative near the beginning)
    private double spp = 400;        // samples per pixel
    private float scrollY = 0;
    private long lastFrame;
    private boolean flinging, scrubOpen;
    private double flingFrom;

    // Lanes: where each track is right now (heights glide when another track is tapped)
    private final java.util.Map<String, Float> grown = new java.util.HashMap<>();
    private float[] laneY = new float[0], laneHt = new float[0], laneF = new float[0];
    private float lanesEnd;

    // Overview strip
    private float[] map;
    private boolean mapDirty = true;

    // Selection state (public for the editor)
    public int selectedTrack = 0;
    public String selectedClipId;
    public long selA = -1, selB = -1;
    /** When on, dragging in a lane selects a time range instead of scrolling. */
    public boolean selectMode;

    // Gesture state
    private Mode mode = Mode.NONE;
    private float downX, downY, lastX, lastY;
    private int dragTrackFrom, dragTrackTo;
    private Clip dragClip;           // working copy while moving or trimming
    private long dragGrabOffset;
    private long dragOrigStart;
    private boolean snapped;
    // CapCut-style reordering (long press on a clip): clips shown as equal tiles.
    private final float tileW, tileGap;
    private String roId;
    private int roFrom, roTo, roIndex, roOrigIndex;
    private float roX0, roX;
    private float[] rawBuf = new float[0];

    public TimelineView(Context c, Host host) {
        super(c);
        this.host = host;
        d = Theme.dpf(c, 1);
        mapTop = 8 * d;
        mapH = 30 * d;
        rulerTop = mapTop + mapH + 6 * d;
        rulerH = 26 * d;
        lanesTop = rulerTop + rulerH + 4 * d;
        labelH = 32 * d;
        thinH = 28 * d;
        gapH = 7 * d;
        addH = 50 * d;
        edgeZone = 26 * d;
        snapPx = 12 * d;
        touchSlop = 8 * d;
        tileW = 66 * d;
        tileGap = 6 * d;
        text.setColor(Theme.TEXT);
        text.setTextSize(13.5f * d);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        small.setColor(Theme.TEXT2);
        small.setTextSize(11 * d);
        wave.setStrokeCap(Paint.Cap.ROUND);
        wave.setStyle(Paint.Style.STROKE);
        scroller = new OverScroller(c);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setHapticFeedbackEnabled(true);

        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onSingleTapUp(MotionEvent e) { tap(e.getX(), e.getY()); return true; }

            @Override public void onLongPress(MotionEvent e) { longPress(e.getX(), e.getY()); }

            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (mode != Mode.SCRUB || Math.abs(vx) < 300 * d) return false;
                flinging = true;
                flingFrom = host.engine().position();
                scroller.fling(0, 0, (int) -vx, 0, Integer.MIN_VALUE / 2, Integer.MAX_VALUE / 2, 0, 0);
                postInvalidateOnAnimation();
                return true;
            }
        });
        gestures.setIsLongpressEnabled(true);
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector g) {
                mode = Mode.ZOOM;
                cancelDrag();
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector g) {
                spp = clamp(spp / g.getScaleFactor(), 2, 24000);   // around the playhead
                invalidate();
                return true;
            }
        });
        host.sources().setListener(id -> { mapDirty = true; postInvalidate(); });
    }

    // ------------------------------------------------------------------ geometry

    private float headX() { return getWidth() / 2f; }

    private float xOf(long s) { return (float) ((s - viewStart) / spp); }

    private long sampleAt(float x) { return Math.max(0, Math.round(viewStart + x * spp)); }

    /** Audio part of a lane (without its title row). */
    private float bodyTop(int i) { return laneY[i] + labelH * laneF[i]; }

    private float bodyBottom(int i) { return laneY[i] + laneHt[i]; }

    private int trackAt(float y) {
        if (y < lanesTop) return -1;
        int n = Math.min(laneY.length, host.project().tracks.size());
        for (int i = 0; i < n; i++) if (y >= laneY[i] - gapH / 2 && y < laneY[i] + laneHt[i] + gapH / 2) return i;
        return -1;
    }

    private boolean onBody(int i, float y) { return i >= 0 && y >= bodyTop(i) - 2 * d; }

    /** Place the lanes. Heights move towards their goal by `dt` seconds. Returns true while moving. */
    private boolean layoutLanes(float dt) {
        Project p = host.project();
        int n = p.tracks.size();
        if (laneY.length != n) { laneY = new float[n]; laneHt = new float[n]; laneF = new float[n]; }
        float free = getHeight() - lanesTop - addH - (n - 1) * (thinH + gapH) - gapH;
        float tall = (float) clamp(free, 124 * d, 232 * d);
        boolean moving = false;
        float k = dt <= 0 ? 0 : (float) (1 - Math.exp(-dt * 16));
        float sum = 0;
        for (int i = 0; i < n; i++) {
            String id = p.tracks.get(i).id;
            float goal = i == selectedTrack ? 1f : 0f;
            Float f = grown.get(id);
            if (f == null) f = grown.isEmpty() || n == 1 ? goal : 0f;
            if (Math.abs(goal - f) < 0.004f) f = goal; else { f += (goal - f) * k; moving = true; }
            grown.put(id, f);
            laneF[i] = f;
            laneHt[i] = thinH + (tall - thinH) * f;
            sum += laneHt[i] + gapH;
        }
        lanesEnd = lanesTop + sum;
        scrollY = (float) clamp(scrollY, 0, maxScrollY());
        float y = lanesTop - scrollY;
        for (int i = 0; i < n; i++) { laneY[i] = y; y += laneHt[i] + gapH; }
        return moving;
    }

    private float maxScrollY() { return Math.max(0, lanesEnd + addH - getHeight()); }

    /** The last moment the playhead can go to. */
    public long lastPos() {
        long e = projectEnd();
        if (dragClip != null) e = Math.max(e, dragClip.end()) + sr * 20L;
        return e;
    }

    private long projectEnd() {
        long e = host.project().duration();
        for (Track t : host.project().tracks) if (!t.click) e = Math.max(e, t.end());
        return e;
    }

    private void scrubTo(double pos) {
        scrubOpen = true;
        long to = Math.round(clamp(pos, 0, lastPos()));
        host.onScrub(to);
        shown = host.engine().position();
        viewStart = shown - headX() * spp;
        invalidate();
    }

    private void endScrub() {
        flinging = false;
        if (scrubOpen) { scrubOpen = false; host.onScrubEnd(); }
    }

    /**
     * Move the view with the playhead. While playing it runs on its own clock and is only nudged
     * towards the engine's position, because that one arrives in small jumps. Returns true while
     * it still has to move.
     */
    private boolean followPlayhead(float dt) {
        double pos = host.engine().position();
        boolean more = false;
        if (scrubOpen) shown = pos;
        else if (host.engine().isBusy()) {
            if (host.engine().prerollRemaining() <= 0) shown += dt * sr;
            double err = pos - shown;
            shown = Math.abs(err) > sr * 0.25 ? pos : shown + err * Math.min(1, dt * 7);
        } else {
            double err = pos - shown, page = getWidth() * spp * 0.6;
            if (Math.abs(err) > page) shown = pos - Math.signum(err) * page;
            err = pos - shown;
            if (Math.abs(err) < spp) shown = pos;
            else { shown += err * (1 - Math.exp(-dt * 15)); more = true; }
        }
        viewStart = shown - headX() * spp;
        return more;
    }

    /** A comfortable zoom: about 14 seconds on screen, or all of a short project. */
    public void defaultZoom() {
        float w = Math.max(1, getWidth());
        double all = host.project().duration() * 1.15 / (w / 2);
        spp = clamp(all <= 0 ? sr * 14.0 / w : Math.min(Math.max(all, sr * 5.0 / w), sr * 14.0 / w), 2, 24000);
        shown = host.engine().position();
        invalidate();
    }

    /** The project changed: draw the overview again. */
    public void projectChanged() { mapDirty = true; invalidate(); }

    public void ensureTrackVisible(int i) {
        // The lane grows first; scroll to it once it has its height.
        postDelayed(() -> {
            if (i < 0 || i >= laneY.length) return;
            if (laneY[i] < lanesTop) scrollY += laneY[i] - lanesTop;
            else if (laneY[i] + laneHt[i] > getHeight()) scrollY += laneY[i] + laneHt[i] - getHeight() + gapH;
            invalidate();
        }, 260);
        invalidate();
    }

    public boolean hasRange() { return selA >= 0 && selB > selA; }

    public void clearRange() { selA = selB = -1; }

    public Clip selectedClip() {
        Project p = host.project();
        if (selectedClipId == null || selectedTrack < 0 || selectedTrack >= p.tracks.size()) return null;
        return p.tracks.get(selectedTrack).find(selectedClipId);
    }

    public Track selectedTrackOrNull() {
        Project p = host.project();
        return selectedTrack >= 0 && selectedTrack < p.tracks.size() ? p.tracks.get(selectedTrack) : null;
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public void computeScroll() {
        if (!flinging) return;
        if (scroller.computeScrollOffset()) {
            double to = flingFrom + scroller.getCurrX() * spp;
            scrubTo(to);
            if (to <= 0 || to >= lastPos()) { scroller.forceFinished(true); endScrub(); }
            postInvalidateOnAnimation();
        } else endScrub();
    }

    @Override
    protected void onDraw(Canvas c) {
        long now = System.nanoTime();
        float dt = lastFrame == 0 ? 0 : Math.min(0.1f, (now - lastFrame) / 1e9f);
        Project p = host.project();
        AudioEngine eng = host.engine();
        int w = getWidth(), h = getHeight();
        boolean more = followPlayhead(dt == 0.1f && !eng.isBusy() ? 0.016f : dt);
        more |= layoutLanes(dt == 0.1f ? 0.016f : dt);
        more |= edgeScroll();
        keepBackGestureAway();
        lastFrame = now;
        if (more) postInvalidateOnAnimation();

        c.drawColor(Theme.BG);
        String recTrack = eng.recordingTrackId();
        c.save();
        c.clipRect(0, lanesTop - 2 * d, w, h);
        for (int i = 0; i < p.tracks.size(); i++) {
            if (laneY[i] > h || bodyBottom(i) < lanesTop) continue;
            drawLane(c, p, eng, i, recTrack);
        }
        // Clip being moved or trimmed
        if (dragClip != null) {
            int ti = mode == Mode.MOVE ? dragTrackTo : dragTrackFrom;
            drawClip(c, dragClip, ti, Theme.trackColor(p, dragTrackFrom), true, 1f);
        }
        if (mode == Mode.REORDER && roTo < p.tracks.size()) {
            Clip cl = p.tracks.get(roFrom).find(roId);
            if (cl != null) drawTile(c, cl, roX - tileW / 2f, bodyTop(roTo) - 6 * d, bodyBottom(roTo) - 6 * d, Theme.trackColor(p, roFrom), true);
        }
        drawRange(c, p);
        drawAddRow(c, w, h);
        if (p.duration() == 0 && !eng.isBusy()) drawEmpty(c, p);
        c.restore();

        drawRuler(c, w);
        drawMap(c, p, w);
        // Markers and playhead
        paint.setStyle(Paint.Style.FILL);
        for (com.mohammed.audiostudio.model.Marker m : p.markers) {
            float mx = xOf(m.pos);
            if (mx < 0 || mx > w) continue;
            paint.setColor(Theme.alpha(Theme.AMBER, 0.5f));
            float end = Math.min(h, lanesEnd - scrollY);
            for (float y = lanesTop; y < end; y += 8 * d) c.drawRect(mx - 0.6f * d, y, mx + 0.6f * d, Math.min(end, y + 4 * d), paint);
        }
        float px = headX(), pt = rulerTop + rulerH - 5 * d, pb = Math.min(h - 6 * d, Math.max(lanesEnd - scrollY + 2 * d, lanesTop + 60 * d));
        int pc = eng.state() == AudioEngine.State.RECORDING ? Theme.RED : Theme.TEXT;
        paint.setColor(Theme.alpha(Theme.BG, 0.55f));
        c.drawRect(px - 2.2f * d, pt, px + 2.2f * d, pb, paint);
        paint.setColor(pc);
        r.set(px - 1 * d, pt, px + 1 * d, pb);
        c.drawRoundRect(r, d, d, paint);
        r.set(px - 5 * d, pt - 3 * d, px + 5 * d, pt + 7 * d);
        c.drawRoundRect(r, 3.5f * d, 3.5f * d, paint);
        if (mode == Mode.MOVE && dragClip != null) drawMoveLabel(c, bodyTop(dragTrackTo));
    }

    private final android.graphics.Rect noBack = new android.graphics.Rect();

    /**
     * Dragging a handle or the sound from the side of the screen must not count as Android's
     * "back" swipe. The system allows 200 dp for this, so it covers the open track.
     */
    private void keepBackGestureAway() {
        if (selectedTrack < 0 || selectedTrack >= laneY.length) return;
        int bottom = Math.round(Math.min(getHeight(), bodyBottom(selectedTrack)));
        int top = Math.round(Math.max(lanesTop, Math.max(bodyTop(selectedTrack), bottom - 198 * d)));
        if (noBack.top == top && noBack.bottom == bottom && noBack.right == getWidth() || bottom <= top) return;
        noBack.set(0, top, getWidth(), bottom);
        setSystemGestureExclusionRects(java.util.Collections.singletonList(new android.graphics.Rect(noBack)));
    }

    private void drawLane(Canvas c, Project p, AudioEngine eng, int i, String recTrack) {
        Track t = p.tracks.get(i);
        int w = getWidth();
        float f = laneF[i], top = bodyTop(i), bottom = bodyBottom(i);
        int color = Theme.trackColor(p, i);
        float loud = p.audible(t) ? 1f : 0.35f;
        // Quiet bed the clips sit on
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.alpha(Theme.SURFACE, 0.35f + 0.65f * f));
        float left = Math.max(-20 * d, xOf(0));
        r.set(left, top, w + 20 * d, bottom);
        float rad = (7 + 7 * f) * d;
        c.drawRoundRect(r, rad, rad, paint);

        if (mode == Mode.REORDER && (i == roFrom || i == roTo)) drawReorderLane(c, t, i, color);
        else {
            for (Clip cl : t.clips) {
                boolean dragged = dragClip != null && cl.id.equals(dragClip.id);
                drawClip(c, cl, i, color, !dragged && i == selectedTrack && cl.id.equals(selectedClipId), dragged ? 0.2f : loud);
            }
            long loopLen = t.loopLength();
            if (loopLen > 0) {
                long k0 = Math.max(1, (long) Math.floor(viewStart / loopLen));
                for (long k = k0; xOf(k * loopLen) < w && k < k0 + 2000; k++) for (Clip cl : t.clips) {
                    Clip ghost = cl.copy();
                    ghost.start += k * loopLen;
                    drawClip(c, ghost, i, color, false, 0.4f * loud);
                }
            }
        }
        if (t.id.equals(recTrack)) drawRecording(c, eng, i);

        if (f > 0.02f) drawTitle(c, p, t, i, color, f, t.id.equals(recTrack));
        if (f < 0.98f) {
            // Thin lane: just its icon at the side
            float cx = w - 22 * d, cy = (top + bottom) / 2;
            paint.setColor(Theme.alpha(Theme.BG, 0.85f * (1 - f)));
            c.drawCircle(cx, cy, 13 * d, paint);
            paint.setColor(Theme.alpha(color, (1 - f) * loud));
            Icons.draw(c, trackIcon(t), cx, cy, 16 * d, paint);
        }
    }

    private static int trackIcon(Track t) {
        return t.sfx ? Icons.SFX : t.click ? Icons.LEVEL : t.loop ? Icons.NOTE : Icons.VOICE;
    }

    /** The row above the open track: icon and name on the right, menu and mute on the left. */
    private void drawTitle(Canvas c, Project p, Track t, int i, int color, float f, boolean rec) {
        float w = getWidth(), cy = laneY[i] + labelH * f / 2f;
        c.save();
        c.clipRect(0, laneY[i], w, bodyTop(i));
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.alpha(rec ? Theme.RED : color, f));
        Icons.draw(c, rec ? Icons.MIC : trackIcon(t), w - 24 * d, cy, 17 * d, paint);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(Theme.alpha(Theme.TEXT, f));
        String name = t.name;
        float max = w * 0.5f;
        if (text.measureText(name) > max) {
            while (name.length() > 1 && text.measureText(name + "…") > max) name = name.substring(0, name.length() - 1);
            name += "…";
        }
        c.drawText(name, w - 40 * d, cy + text.getTextSize() * 0.36f, text);
        float x = w - 40 * d - text.measureText(name) - 10 * d;
        String tag = t.solo ? "انفراد" : t.click || t.loop ? (t.bpm > 0 ? Math.round(t.bpm * t.tempo) + " BPM" : "يتكرر") : null;
        if (tag != null) {
            small.setTextAlign(Paint.Align.RIGHT);
            small.setColor(Theme.alpha(t.solo ? Theme.GREEN : Theme.TEXT2, f));
            c.drawText(tag, x, cy + small.getTextSize() * 0.36f, small);
        }
        paint.setColor(Theme.alpha(Theme.TEXT2, f));
        Icons.draw(c, Icons.MORE, 24 * d, cy, 20 * d, paint);
        paint.setColor(Theme.alpha(t.mute ? Theme.RED : Theme.TEXT2, f));
        Icons.draw(c, t.mute ? Icons.MUTED : Icons.VOLUME, 64 * d, cy, 20 * d, paint);
        c.restore();
    }

    private void drawEmpty(Canvas c, Project p) {
        int i = Math.max(0, Math.min(selectedTrack, laneY.length - 1));
        if (i >= laneY.length) return;
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(Theme.TEXT3);
        c.drawText("اضغط الزر الأحمر وابدأ الكلام", headX(), bodyBottom(i) - 22 * d, text);
    }

    private void drawAddRow(Canvas c, int w, int h) {
        float top = lanesEnd - scrollY;
        if (top > h) return;
        String s = "مسار جديد";
        text.setTextAlign(Paint.Align.RIGHT);
        float tw = text.measureText(s), cy = top + addH / 2 - 2 * d;
        r.set(w - 14 * d - tw - 46 * d, cy - 16 * d, w - 14 * d, cy + 16 * d);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.SURFACE);
        c.drawRoundRect(r, 16 * d, 16 * d, paint);
        paint.setColor(Theme.TEXT2);
        Icons.draw(c, Icons.PLUS, w - 14 * d - 18 * d, cy, 15 * d, paint);
        text.setColor(Theme.TEXT2);
        c.drawText(s, w - 14 * d - 32 * d, cy + text.getTextSize() * 0.36f, text);
        addPill.set(r);
    }

    private final RectF addPill = new RectF();

    private void drawRange(Canvas c, Project p) {
        if (!hasRange() || selectedTrack < 0 || selectedTrack >= p.tracks.size()) return;
        float x1 = xOf(selA), x2 = xOf(selB), top = bodyTop(selectedTrack), bottom = bodyBottom(selectedTrack);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.alpha(Theme.TEXT, 0.20f));
        c.drawRect(x1, top, x2, bottom, paint);
        paint.setColor(Theme.TEXT);
        c.drawRect(x1, top, x2, top + 2 * d, paint);
        c.drawRect(x1, bottom - 2 * d, x2, bottom, paint);
        grip(c, x1, top, bottom, true);
        grip(c, x2, top, bottom, false);
    }

    /** A white handle on the outside of an edge. */
    private void grip(Canvas c, float x, float top, float bottom, boolean left) {
        float gw = 13 * d, rad = 6 * d;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.TEXT);
        r.set(left ? x - gw : x, top, left ? x : x + gw, bottom);
        c.drawRoundRect(r, rad, rad, paint);
        c.drawRect(left ? x - rad : x, top, left ? x : x + rad, bottom, paint);
        paint.setColor(Theme.TEXT3);
        float cx = left ? x - gw / 2 : x + gw / 2, cy = (top + bottom) / 2;
        r.set(cx - d, cy - 9 * d, cx + d, cy + 9 * d);
        c.drawRoundRect(r, d, d, paint);
    }

    /** The lane during reordering: its clips as equal tiles, with a free slot where the tile will land. */
    private void drawReorderLane(Canvas c, Track t, int lane, int color) {
        float top = bodyTop(lane), bottom = bodyBottom(lane);
        int k = 0;
        for (Clip cl : t.clips) {
            if (lane == roFrom && cl.id.equals(roId)) continue;
            if (lane == roTo && k == roIndex) k++;
            drawTile(c, cl, roX0 + k * (tileW + tileGap), top, bottom, color, false);
            k++;
        }
        if (lane == roTo) {
            float x = roX0 + roIndex * (tileW + tileGap);
            r.set(x, top + 2 * d, x + tileW, bottom - 2 * d);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f * d);
            paint.setColor(Theme.alpha(Theme.TEXT, 0.5f));
            c.drawRoundRect(r, 10 * d, 10 * d, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    private void drawTile(Canvas c, Clip cl, float left, float top, float bottom, int color, boolean lifted) {
        if (left + tileW < 0 || left > getWidth()) return;
        float rad = 10 * d;
        r.set(left, top + 2 * d, left + tileW, bottom - 2 * d);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.BG);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setColor(Theme.alpha(color, lifted ? 0.5f : 0.24f));
        c.drawRoundRect(r, rad, rad, paint);
        boolean roomy = bottom - top > 60 * d;
        float[] pk = host.sources().peaks(cl.src);
        float mid = (top + bottom) / 2f - (roomy ? 7 * d : 0), half = (bottom - top) / 2f - (roomy ? 18 : 6) * d;
        if (pk != null && cl.length > 0) {
            float g = Dsp.dbToGain(cl.gainDb);
            int cols = (int) ((tileW - 14 * d) / (4 * d));
            need(cols);
            int n = 0;
            for (int x = 0; x < cols; x++) {
                float v = Math.max(d * 0.5f, level(peak(pk, cl.srcStart + cl.length * x / cols, cl.srcStart + cl.length * (x + 1) / cols) * g) * half);
                n = bar(ahead, n, left + 9 * d + x * 4 * d, mid, v);
            }
            wave.setStrokeWidth(2.2f * d);
            wave.setColor(color);
            c.drawLines(ahead, 0, n, wave);
        }
        if (roomy) {
            small.setColor(Theme.TEXT);
            small.setTextAlign(Paint.Align.CENTER);
            c.drawText(String.format(java.util.Locale.US, "%.1f ث", cl.length / (double) sr), left + tileW / 2f, bottom - 9 * d, small);
        }
        if (lifted) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2 * d);
            paint.setColor(Theme.TEXT);
            c.drawRoundRect(r, rad, rad, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    /** While moving a clip freely: its start time and how far it moved. */
    private void drawMoveLabel(Canvas c, float top) {
        double delta = (dragClip.start - dragOrigStart) / (double) sr;
        String s = Theme.time(dragClip.start, sr, true) + String.format(java.util.Locale.US, "  (%+.1f ث)", delta);
        text.setTextAlign(Paint.Align.CENTER);
        float tw = text.measureText(s), padX = 10 * d;
        float cx = (float) clamp(xOf(dragClip.start), tw / 2 + padX, getWidth() - tw / 2 - padX);
        float cy = Math.max(lanesTop + 16 * d, top - 14 * d);
        r.set(cx - tw / 2 - padX, cy - 14 * d, cx + tw / 2 + padX, cy + 14 * d);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(snapped ? Theme.AMBER : Theme.TEXT);
        c.drawRoundRect(r, 14 * d, 14 * d, paint);
        text.setColor(Theme.BG);
        c.drawText(s, cx, cy + text.getTextSize() * 0.36f, text);
    }

    private void drawClip(Canvas c, Clip cl, int lane, int color, boolean selected, float alpha) {
        float x1 = xOf(cl.start), x2 = xOf(cl.end());
        int w = getWidth();
        if (x2 < -20 * d || x1 > w + 20 * d) return;
        float f = laneF[lane], top = bodyTop(lane), bottom = bodyBottom(lane);
        float gap = Math.min(0.8f * d, (x2 - x1) / 4), rad = (6 + 7 * f) * d;
        // Keep far edges near the screen: huge rectangles are slow and lose precision.
        r.set(Math.max(x1 + gap, -40 * d), top, Math.min(Math.max(x1 + gap + 1, x2 - gap), w + 40 * d), bottom);
        rad = Math.min(rad, r.width() / 2);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.alpha(color, (selected ? 0.30f : 0.17f) * alpha));
        c.drawRoundRect(r, rad, rad, paint);
        drawWave(c, cl.src, cl.srcStart, cl, x1, x2, top, bottom, color, alpha, f);
        if (!selected) return;
        paint.setColor(Theme.TEXT);
        float a = Math.max(x1, -20 * d), b = Math.min(x2, w + 20 * d);
        c.drawRect(a, top, b, top + 2 * d, paint);
        c.drawRect(a, bottom - 2 * d, b, bottom, paint);
        grip(c, x1, top, bottom, true);
        grip(c, x2, top, bottom, false);
        if (x2 - x1 > 60 * d) {
            small.setTextAlign(Paint.Align.LEFT);
            small.setColor(Theme.TEXT);
            String s = String.format(java.util.Locale.US, "%.1f ث", cl.length / (double) sr);
            float tx = (float) clamp(x1 + 10 * d, 10 * d, Math.max(10 * d, x2 - 50 * d)), tw = small.measureText(s);
            r.set(tx - 6 * d, top + 6 * d, tx + tw + 6 * d, top + 24 * d);
            paint.setColor(Theme.alpha(Theme.BG, 0.65f));
            c.drawRoundRect(r, 9 * d, 9 * d, paint);
            c.drawText(s, tx, top + 19 * d, small);
        }
    }

    // Bars of the visible sound: already played, and still to come
    private float[] behind = new float[0], ahead = new float[0];

    private void need(int bars) {
        if (ahead.length < bars * 4 + 8) { ahead = new float[bars * 4 + 8]; behind = new float[bars * 4 + 8]; }
    }

    private static int bar(float[] to, int n, float x, float mid, float v) {
        to[n] = x; to[n + 1] = mid - v; to[n + 2] = x; to[n + 3] = mid + v + 0.1f;
        return n + 4;
    }

    private static float peak(float[] pk, double a, double b) {
        int ia = (int) Math.max(0, a / SourceWriter.PEAK_BLOCK), ib = (int) (b / SourceWriter.PEAK_BLOCK);
        float m = 0f;
        for (int i = ia; i <= ib && i < pk.length; i++) if (pk[i] > m) m = pk[i];
        return m;
    }

    /**
     * The waveform as rounded bars. Each bar belongs to a fixed piece of the sound, so the bars
     * glide with it instead of flickering.
     */
    private void drawWave(Canvas c, String src, long srcStart, Clip cl, float x1, float x2, float top, float bottom,
                          int color, float alpha, float f) {
        float step = (3.2f + 1.2f * f) * d, bw = (1.7f + 0.9f * f) * d;
        double stepS = step * spp;
        float from = Math.max(x1, -step), to = Math.min(x2, getWidth() + step);
        if (to <= from) return;
        float mid = (top + bottom) / 2, half = (bottom - top) / 2 - (3 + 7 * f) * d;
        float g = cl == null ? 1f : Dsp.dbToGain(cl.gainDb);
        long k0 = (long) Math.floor((srcStart + (from - x1) * spp) / stepS), k1 = (long) Math.floor((srcStart + (to - x1) * spp) / stepS);
        need((int) (k1 - k0 + 2));
        Sources sources = host.sources();
        float[] pk = null;
        long raw0 = 0;
        int count = 0;
        if (stepS >= SourceWriter.PEAK_BLOCK * 1.5) {
            pk = sources.peaks(src);
            if (pk == null) return;
        } else {
            raw0 = (long) (k0 * stepS);
            count = (int) ((k1 - k0 + 1) * stepS) + 2;
            if (rawBuf.length < count) rawBuf = new float[count];
            sources.read(src, raw0, rawBuf, 0, count);
        }
        float hx = headX();
        int nb = 0, na = 0;
        for (long k = k0; k <= k1; k++) {
            double s0 = k * stepS;
            float x = x1 + (float) ((s0 + stepS / 2 - srcStart) / spp);
            if (x < x1 + bw * 0.8f || x > x2 - bw * 0.8f) continue;
            float m = 0f;
            if (pk != null) m = peak(pk, s0, s0 + stepS);
            else for (int i = (int) (s0 - raw0), e = Math.min(count, (int) (s0 + stepS - raw0) + 1); i < e; i++) if (i >= 0) m = Math.max(m, Math.abs(rawBuf[i]));
            if (cl != null) m *= g * fade(cl, (long) ((x - x1) * spp));
            float v = Math.max(0.4f * d, level(m) * half);
            if (x < hx) nb = bar(behind, nb, x, mid, v); else na = bar(ahead, na, x, mid, v);
        }
        wave.setStrokeWidth(bw);
        wave.setColor(Theme.alpha(color, 0.5f * alpha));
        c.drawLines(behind, 0, nb, wave);
        wave.setColor(Theme.alpha(color, alpha));
        c.drawLines(ahead, 0, na, wave);
    }

    private void drawRecording(Canvas c, AudioEngine eng, int lane) {
        String id = eng.recordingSourceId();
        if (id == null) return;
        long start = eng.recordingStart();
        long len = host.sources().length(id);
        long off = eng.liveOffset(len);   // going round a part: show the take being sung now
        float x1 = xOf(start), x2 = Math.max(x1 + 2, Math.min(xOf(start + len - off), headX()));
        float top = bodyTop(lane), bottom = bodyBottom(lane), rad = 12 * d;
        paint.setStyle(Paint.Style.FILL);
        r.set(Math.max(x1, -40 * d), top, x2, bottom);
        paint.setColor(Theme.BG);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setColor(Theme.alpha(Theme.RED, 0.22f));
        c.drawRoundRect(r, rad, rad, paint);
        drawWave(c, id, off, null, x1, x2, top, bottom, Theme.RED, 1.6f, laneF[lane]);
    }

    private static float fade(Clip c, long k) {
        float g = 1f;
        if (c.fadeIn > Edits.EDGE_FADE && k < c.fadeIn) g *= Dsp.fadeCurve(Math.max(0f, (float) k / c.fadeIn));
        long fromEnd = c.length - k;
        if (c.fadeOut > Edits.EDGE_FADE && fromEnd < c.fadeOut) g *= Dsp.fadeCurve(Math.max(0f, (float) fromEnd / c.fadeOut));
        return g;
    }

    /** Peak to display height (0..1): quiet voice is still visible, and loud words stand out. */
    public static float level(float peak) {
        if (peak <= 1e-5f) return 0f;
        float v = (float) clamp(1 + Dsp.gainToDb(peak) / 46f, 0, 1);
        return (float) Math.pow(v, 1.7);
    }

    private void drawRuler(Canvas c, int w) {
        double secPerPx = spp / sr;
        double[] steps = {0.1, 0.25, 0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300, 600};
        double step = steps[steps.length - 1];
        for (double s : steps) if (s / secPerPx >= 74 * d) { step = s; break; }
        double t0 = Math.max(0, Math.floor(viewStart / sr / step) * step);
        float ty = rulerTop + 12 * d;
        small.setTextAlign(Paint.Align.CENTER);
        paint.setStyle(Paint.Style.FILL);
        float sub = (float) (step / secPerPx / 5);
        for (double t = t0; ; t += step) {
            float x = xOf(Math.round(t * sr));
            if (x > w + 40 * d) break;
            small.setColor(Theme.TEXT3);
            c.drawText(Theme.time(Math.round(t * sr), sr, step < 1), x, ty, small);
            paint.setColor(Theme.STROKE);
            for (int k = 1; k < 5; k++) c.drawCircle(x + sub * k, ty - 4 * d, 1.1f * d, paint);
        }
        for (com.mohammed.audiostudio.model.Marker m : host.project().markers) {
            float mx = xOf(m.pos);
            if (mx < -200 * d || mx > w) continue;
            String lab = m.label == null || m.label.isEmpty() ? "•" : (m.label.length() > 12 ? m.label.substring(0, 12) + "…" : m.label);
            small.setTextAlign(Paint.Align.LEFT);
            float tw = small.measureText(lab);
            r.set(mx, rulerTop - 1 * d, mx + tw + 12 * d, rulerTop + 17 * d);
            paint.setColor(Theme.AMBER);
            c.drawRoundRect(r, 6 * d, 6 * d, paint);
            small.setColor(Theme.BG);
            c.drawText(lab, mx + 6 * d, ty, small);
        }
    }

    // ---- the strip with the whole project

    private float mapLeft() { return 14 * d; }

    private float mapWidth() { return Math.max(1, getWidth() - 28 * d); }

    private void drawMap(Canvas c, Project p, int w) {
        float left = mapLeft(), mw = mapWidth(), mid = mapTop + mapH / 2;
        r.set(left, mapTop, left + mw, mapTop + mapH);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.SURFACE);
        c.drawRoundRect(r, 10 * d, 10 * d, paint);
        long total = projectEnd();
        if (total <= 0) return;
        float step = 3 * d;
        int bins = (int) ((mw - 16 * d) / step);
        if (mapDirty || map == null || map.length != bins) buildMap(p, bins, total);
        float ox = left + 8 * d, ow = bins * step;
        // What is on screen now
        float a = (float) clamp(ox + viewStart / total * ow, ox - 4 * d, ox + ow), b = (float) clamp(ox + (viewStart + w * spp) / total * ow, ox, ox + ow + 4 * d);
        r.set(a, mapTop + 3 * d, Math.max(b, a + 6 * d), mapTop + mapH - 3 * d);
        paint.setColor(Theme.alpha(Theme.TEXT, 0.10f));
        c.drawRoundRect(r, 7 * d, 7 * d, paint);
        need(bins);
        float hx = (float) (ox + Math.min(1, shown / total) * ow);
        int nb = 0, na = 0;
        for (int i = 0; i < bins; i++) {
            float x = ox + (i + 0.5f) * step, v = Math.max(0.3f * d, map[i] * (mapH / 2 - 7 * d));
            if (x < hx) nb = bar(behind, nb, x, mid, v); else na = bar(ahead, na, x, mid, v);
        }
        wave.setStrokeWidth(1.6f * d);
        wave.setColor(Theme.alpha(Theme.ACCENT, 0.95f));
        c.drawLines(behind, 0, nb, wave);
        wave.setColor(Theme.TEXT3);
        c.drawLines(ahead, 0, na, wave);
        if (hasRange()) {
            paint.setColor(Theme.alpha(Theme.TEXT, 0.25f));
            c.drawRect(ox + Math.min(1f, (float) selA / total) * ow, mapTop + 3 * d, ox + Math.min(1f, (float) selB / total) * ow, mapTop + mapH - 3 * d, paint);
        }
        paint.setColor(Theme.TEXT);
        r.set(hx - 1 * d, mapTop + 2 * d, hx + 1 * d, mapTop + mapH - 2 * d);
        c.drawRoundRect(r, d, d, paint);
    }

    private void buildMap(Project p, int bins, long total) {
        map = new float[bins];
        mapDirty = false;
        for (Track t : p.tracks) {
            if (t.click || t.mute || (t.loop && p.tracks.size() > 1)) continue;
            for (Clip cl : t.clips) {
                float[] pk = host.sources().peaks(cl.src);
                if (pk == null) { mapDirty = true; continue; }   // drawn again when it is ready
                float g = Dsp.dbToGain(cl.gainDb);
                int a = (int) Math.max(0, cl.start * bins / total), b = (int) Math.min(bins - 1, (cl.end() - 1) * bins / total);
                for (int i = a; i <= b; i++) {
                    double s0 = Math.max(cl.start, (double) i * total / bins), s1 = Math.min(cl.end(), (double) (i + 1) * total / bins);
                    if (s1 > s0) map[i] = Math.max(map[i], level(peak(pk, s0 - cl.start + cl.srcStart, s1 - cl.start + cl.srcStart) * g));
                }
            }
        }
    }

    private void jumpFromMap(float x) {
        float step = 3 * d;
        float ox = mapLeft() + 8 * d, ow = (int) ((mapWidth() - 16 * d) / step) * step;
        scrubTo(clamp((x - ox) / ow, 0, 1) * projectEnd());
    }

    // ------------------------------------------------------------------ touch

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (laneY.length != host.project().tracks.size()) layoutLanes(0);
        scaler.onTouchEvent(e);
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            scroller.forceFinished(true);
            flinging = false;
            down(e.getX(), e.getY());
        }
        if (mode != Mode.ZOOM && e.getPointerCount() == 1) gestures.onTouchEvent(e);
        if (action == MotionEvent.ACTION_MOVE && mode != Mode.ZOOM && e.getPointerCount() == 1) move(e.getX(), e.getY());
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) up(action == MotionEvent.ACTION_CANCEL);
        return true;
    }

    private boolean editable() { return !host.engine().isBusy(); }

    private boolean recording() { return host.engine().state() == AudioEngine.State.RECORDING; }

    private Mode pending = Mode.NONE;

    private void down(float x, float y) {
        downX = lastX = x;
        downY = lastY = y;
        mode = Mode.NONE;
        // A drag anywhere moves through the sound, unless it starts on a handle.
        pending = recording() ? Mode.VSCROLL : Mode.SCRUB;
        if (recording()) return;
        if (y < mapTop + mapH + 4 * d) {
            if (lastPos() <= 0) return;
            mode = Mode.MAP;
            jumpFromMap(x);
            return;
        }
        if (!editable()) return;
        int ti = trackAt(y);
        if (ti < 0 || ti != selectedTrack || !onBody(ti, y)) return;
        if (hasRange()) {
            float da = Math.abs(x - (xOf(selA) - 6 * d)), db = Math.abs(x - (xOf(selB) + 6 * d));
            if (Math.min(da, db) < edgeZone) { pending = da < db ? Mode.SEL_A : Mode.SEL_B; return; }
        }
        Clip sel = selectedClip();
        if (sel != null) {
            float da = Math.abs(x - (xOf(sel.start) - 6 * d)), db = Math.abs(x - (xOf(sel.end()) + 6 * d));
            // On a short clip the inside belongs to moving, the handles are outside.
            boolean inside = x > xOf(sel.start) && x < xOf(sel.end());
            float zone = inside ? Math.min(edgeZone, (xOf(sel.end()) - xOf(sel.start)) / 3) : edgeZone;
            if (Math.min(da, db) < zone) { pending = da < db ? Mode.TRIM_L : Mode.TRIM_R; return; }
        }
        if (selectMode) pending = Mode.SELECT_START;
    }

    private void move(float x, float y) {
        if (mode == Mode.NONE) {
            if (Math.hypot(x - downX, y - downY) < touchSlop) return;
            mode = pending;
            if (mode == Mode.SCRUB && maxScrollY() > 0 && Math.abs(y - downY) > Math.abs(x - downX) * 1.4f) mode = Mode.VSCROLL;
            if (mode == Mode.TRIM_L || mode == Mode.TRIM_R) startDrag();
            if (mode == Mode.SELECT_START) {
                selectedClipId = null;
                selA = selB = snap(sampleAt(downX), null);
                mode = Mode.SELECT;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
        float dx = x - lastX, dy = y - lastY;
        lastX = x; lastY = y;
        switch (mode) {
            case SCRUB: scrubTo(host.engine().position() - dx * spp); break;
            case MAP: jumpFromMap(x); break;
            case VSCROLL: scrollY = (float) clamp(scrollY - dy, 0, maxScrollY()); break;
            default: drag(x, y); break;
        }
        invalidate();
    }

    /** Apply the finger position to what is being dragged. Also called while the edge scrolls. */
    private void drag(float x, float y) {
        switch (mode) {
            case SELECT:
            case SEL_B: {
                selB = snap(sampleAt(x), null);
                normaliseRange();
                break;
            }
            case SEL_A: {
                selA = snap(sampleAt(x), null);
                normaliseRange();
                break;
            }
            case MOVE: {
                long raw = Math.max(0, sampleAt(x) - dragGrabOffset);
                long start = snapClip(raw, dragClip.length, dragClip.id);
                boolean now = start != raw;
                if (now && !snapped) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                snapped = now;
                dragClip.start = start;
                int ti = trackAt(y);
                if (ti >= 0) dragTrackTo = ti;
                break;
            }
            case REORDER: {
                roX = x;
                int ti = trackAt(y);
                if (ti >= 0) roTo = ti;
                int count = host.project().tracks.get(roTo).clips.size() - (roTo == roFrom ? 1 : 0);
                int idx = (int) Math.floor((x - roX0 + tileGap / 2f) / (tileW + tileGap));
                idx = Math.max(0, Math.min(count, idx));
                if (idx != roIndex) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                roIndex = idx;
                break;
            }
            case TRIM_L: Edits.trimStart(dragClip, snap(sampleAt(x), dragClip.id)); break;
            case TRIM_R: Edits.trimEnd(dragClip, snap(sampleAt(x), dragClip.id), host.sources().length(dragClip.src)); break;
            default: break;
        }
    }

    /** Holding something near the side of the screen keeps the sound moving. Returns true while it does. */
    private boolean edgeScroll() {
        boolean tiles = mode == Mode.REORDER;
        if (!tiles && mode != Mode.MOVE && mode != Mode.TRIM_L && mode != Mode.TRIM_R && mode != Mode.SELECT
                && mode != Mode.SEL_A && mode != Mode.SEL_B) return false;
        float zone = 34 * d;
        int dir = lastX > getWidth() - zone ? 1 : lastX < zone ? -1 : 0;
        // Only when the finger went towards the side: a handle can start there.
        if (dir == 0 || dir * (lastX - downX) < touchSlop) return false;
        if (tiles) roX0 -= dir * 6 * d;
        else scrubTo(host.engine().position() + dir * 6 * d * spp);
        drag(lastX, lastY);
        return true;
    }

    private void normaliseRange() {
        if (selA > selB) {
            long t = selA; selA = selB; selB = t;
            if (mode == Mode.SEL_A) mode = Mode.SEL_B; else if (mode == Mode.SEL_B || mode == Mode.SELECT) mode = Mode.SEL_A;
        }
        host.onSelectionChanged();
    }

    private void startDrag() {
        Clip sel = selectedClip();
        if (sel == null) { mode = Mode.SCRUB; return; }
        dragClip = sel.copy();
        dragTrackFrom = dragTrackTo = selectedTrack;
        dragGrabOffset = sampleAt(downX) - sel.start;
        dragOrigStart = sel.start;
        snapped = false;
    }

    private void cancelDrag() {
        dragClip = null;
        roId = null;
        invalidate();
    }

    private void up(boolean cancelled) {
        if (mode == Mode.REORDER && roId != null && !cancelled) commitReorder();
        roId = null;
        if (dragClip != null && !cancelled) commitDrag();
        dragClip = null;
        if (!flinging) endScrub();
        if (mode == Mode.SELECT || mode == Mode.SEL_A || mode == Mode.SEL_B) {
            if (selB - selA < sr / 50) clearRange();
            // One selection per press of the "select" button, then back to normal scrolling.
            if (mode == Mode.SELECT) selectMode = false;
            host.onSelectionChanged();
        }
        mode = Mode.NONE;
        invalidate();
    }

    private void commitDrag() {
        Project p = host.project();
        Track from = p.tracks.get(dragTrackFrom);
        Clip orig = from.find(dragClip.id);
        if (orig == null) return;
        boolean changed = orig.start != dragClip.start || orig.length != dragClip.length
                || orig.srcStart != dragClip.srcStart || dragTrackFrom != dragTrackTo;
        if (!changed) return;
        host.beforeEdit();
        if (mode == Mode.MOVE) {
            from.clips.remove(orig);
            Track to = p.tracks.get(dragTrackTo);
            Edits.insertOverwrite(to, dragClip.copy());
            selectedTrack = dragTrackTo;
        } else {
            orig.start = dragClip.start;
            orig.srcStart = dragClip.srcStart;
            orig.length = dragClip.length;
            orig.fadeIn = dragClip.fadeIn;
            orig.fadeOut = dragClip.fadeOut;
            orig.clampFades();
        }
        selectedClipId = dragClip.id;
        host.afterEdit(true);
        host.onSelectionChanged();
    }

    private void commitReorder() {
        Project p = host.project();
        if (roFrom >= p.tracks.size() || roTo >= p.tracks.size()) return;
        Track from = p.tracks.get(roFrom), to = p.tracks.get(roTo);
        if (from.find(roId) == null) return;
        if (roFrom == roTo && roIndex == roOrigIndex) return; // put back where it was
        host.beforeEdit();
        if (roFrom == roTo) Edits.reorder(from, roId, roIndex);
        else Edits.moveToTrack(from, to, roId, roIndex);
        selectedTrack = roTo;
        selectedClipId = roId;
        host.afterEdit(true);
        host.onSelectionChanged();
    }

    private void tap(float x, float y) {
        Project p = host.project();
        if (y < mapTop + mapH + 4 * d) return;
        if (y < lanesTop) {
            com.mohammed.audiostudio.model.Marker hit = null;
            float best = Float.MAX_VALUE;
            for (com.mohammed.audiostudio.model.Marker m : p.markers) {
                float dist = x - xOf(m.pos);
                if (dist >= -10 * d && dist <= 64 * d && Math.abs(dist) < best) { hit = m; best = Math.abs(dist); }
            }
            if (hit != null) host.onMarkerTap(hit);
            else host.onSeek(Math.min(lastPos(), sampleAt(x)));
            return;
        }
        if (addPill.contains(x, y) && y > lanesEnd - scrollY) {
            if (editable()) host.onAddTrack();
            return;
        }
        int ti = trackAt(y);
        if (ti < 0) {
            selectedClipId = null;
            clearRange();
            host.onSelectionChanged();
            return;
        }
        if (ti != selectedTrack) {      // a thin track: open it
            if (recording()) return;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            selectedTrack = ti;
            selectedClipId = null;
            clearRange();
            host.onSelectionChanged();
            ensureTrackVisible(ti);
            return;
        }
        Track t = p.tracks.get(ti);
        if (!onBody(ti, y)) {
            if (x > 44 * d && x < 88 * d) { t.mute = !t.mute; mapDirty = true; host.afterEdit(false); }
            else if (x <= 44 * d || x > getWidth() * 0.45f) host.onTrackMenu(ti);
            invalidate();
            return;
        }
        long s = sampleAt(x);
        if (hasRange()) {
            if (s < selA || s > selB) clearRange();
            host.onSelectionChanged();
            return;
        }
        Clip hit = xOf(0) > x ? null : Edits.clipAt(t, s);
        selectedClipId = hit == null || hit.id.equals(selectedClipId) ? null : hit.id;
        host.onSelectionChanged();
        invalidate();
    }

    private void longPress(float x, float y) {
        if (y < lanesTop || !editable() || mode != Mode.NONE) return;
        int ti = trackAt(y);
        if (ti < 0 || !onBody(ti, y)) return;
        if (pending != Mode.SCRUB && pending != Mode.SELECT_START) return;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        Track track = host.project().tracks.get(ti);
        Clip hit = xOf(0) > x ? null : Edits.clipAt(track, sampleAt(x));
        boolean chosen = hit != null && ti == selectedTrack && hit.id.equals(selectedClipId);
        selectedTrack = ti;
        if (hit == null || selectMode) {
            // Empty place: start selecting a part.
            selectedClipId = null;
            selA = selB = snap(sampleAt(x), null);
            mode = Mode.SELECT;
        } else if (chosen || track.sfx || track.clips.size() == 1) {
            // Pick the clip up and put it anywhere.
            selectedClipId = hit.id;
            clearRange();
            startDrag();
            mode = Mode.MOVE;
        } else {
            // Several recordings: they shrink to tiles (CapCut style) to change their order.
            track.sort();
            selectedClipId = hit.id;
            clearRange();
            roId = hit.id;
            roFrom = roTo = ti;
            roOrigIndex = roIndex = track.clips.indexOf(hit);
            roX0 = x - (roIndex * (tileW + tileGap) + tileW / 2f);
            roX = x;
            mode = Mode.REORDER;
        }
        host.onSelectionChanged();
        invalidate();
    }

    // ------------------------------------------------------------------ snapping

    private long snap(long s, String ignoreClip) {
        long best = s;
        float bestD = snapPx;
        Project p = host.project();
        long[] extra = {0, host.engine().position()};
        for (long e : extra) {
            float d = Math.abs(xOf(e) - xOf(s));
            if (d < bestD) { bestD = d; best = e; }
        }
        for (com.mohammed.audiostudio.model.Marker m : p.markers) {
            float d = Math.abs(xOf(m.pos) - xOf(s));
            if (d < bestD) { bestD = d; best = m.pos; }
        }
        for (Track t : p.tracks) for (Clip c : t.clips) {
            if (c.id.equals(ignoreClip)) continue;
            for (long e : new long[]{c.start, c.end()}) {
                float d = Math.abs(xOf(e) - xOf(s));
                if (d < bestD) { bestD = d; best = e; }
            }
        }
        return best;
    }

    private long snapClip(long start, long len, String id) {
        long a = snap(start, id);
        if (a != start) return a;
        long b = snap(start + len, id);
        return Math.max(0, b - len);
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
}
