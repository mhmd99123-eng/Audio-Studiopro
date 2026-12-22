package com.mohammed.audiostudio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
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

/** Multi-track timeline: ruler, track headers, clips with waveforms, selection and playhead. */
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

    private enum Mode { NONE, PAN, MOVE, TRIM_L, TRIM_R, SELECT, SEL_A, SEL_B, SCRUB, ZOOM, SELECT_START, REORDER }

    private final Host host;
    private final int sr = Project.SAMPLE_RATE;
    private final float rulerH, laneH, headerW, addH, edgeZone, snapPx, touchSlop;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wave = new Paint();
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaler;
    private final OverScroller scroller;

    // View state
    private double viewStart = 0;    // samples at the left edge of the lanes
    private double spp = 400;        // samples per pixel
    private float scrollY = 0;

    // Selection state (public for the editor)
    public int selectedTrack = 0;
    public String selectedClipId;
    public long selA = -1, selB = -1;
    /** When on, dragging in a lane selects a time range instead of scrolling. */
    public boolean selectMode;

    // Gesture state
    private Mode mode = Mode.NONE;
    private float downX, downY, lastX, lastY;
    private boolean touching;
    private int dragTrackFrom, dragTrackTo;
    private Clip dragClip;           // working copy while moving or trimming
    private long dragGrabOffset;
    private long dragOrigStart;
    private boolean snapped;
    // CapCut-style reordering (long press on a clip): clips shown as equal tiles.
    private final float tileW, tileGap;
    private String roId;
    private int roFrom, roTo, roIndex, roOrigIndex;
    private float roX0, roX, roY;
    private float[] rawBuf = new float[0];

    public TimelineView(Context c, Host host) {
        super(c);
        this.host = host;
        rulerH = Theme.dpf(c, 30);
        laneH = Theme.dpf(c, 92);
        headerW = Theme.dpf(c, 84);
        addH = Theme.dpf(c, 56);
        edgeZone = Theme.dpf(c, 22);
        snapPx = Theme.dpf(c, 12);
        touchSlop = Theme.dpf(c, 8);
        tileW = Theme.dpf(c, 66);
        tileGap = Theme.dpf(c, 6);
        text.setColor(Theme.TEXT);
        text.setTextSize(Theme.dpf(c, 13));
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        small.setColor(Theme.TEXT2);
        small.setTextSize(Theme.dpf(c, 10));
        wave.setStrokeWidth(1f);
        scroller = new OverScroller(c);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setHapticFeedbackEnabled(true);

        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onSingleTapUp(MotionEvent e) { tap(e.getX(), e.getY()); return true; }

            @Override public void onLongPress(MotionEvent e) { longPress(e.getX(), e.getY()); }

            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (mode != Mode.PAN) return false;
                int startX = (int) (viewStart / spp);
                scroller.fling(startX, (int) scrollY, (int) -vx, (int) -vy, 0, Integer.MAX_VALUE, 0, (int) maxScrollY());
                postInvalidateOnAnimation();
                return true;
            }
        });
        gestures.setIsLongpressEnabled(true);
        scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                mode = Mode.ZOOM;
                cancelDrag();
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector d) {
                double anchor = sampleAt(d.getFocusX());
                spp = clamp(spp / d.getScaleFactor(), 2, 24000);
                viewStart = Math.max(0, anchor - (d.getFocusX() - headerW) * spp);
                invalidate();
                return true;
            }
        });
        host.sources().setListener(id -> postInvalidate());
    }

    // ------------------------------------------------------------------ geometry

    private float xOf(long s) { return (float) (headerW + (s - viewStart) / spp); }

    private long sampleAt(float x) { return Math.max(0, Math.round(viewStart + (x - headerW) * spp)); }

    private float laneTop(int i) { return rulerH + i * laneH - scrollY; }

    private int trackAt(float y) {
        if (y < rulerH) return -1;
        int i = (int) Math.floor((y - rulerH + scrollY) / laneH);
        return i >= 0 && i < host.project().tracks.size() ? i : -1;
    }

    private boolean inAddRow(float y) {
        float top = laneTop(host.project().tracks.size());
        return y >= top && y < top + addH;
    }

    private float maxScrollY() {
        return Math.max(0, rulerH + host.project().tracks.size() * laneH + addH - getHeight());
    }

    public double visibleSpan() { return Math.max(1, (getWidth() - headerW) * spp); }

    /** Fit the whole project (or 30 s when empty) into the view. */
    public void zoomToFit() {
        long d = Math.max(host.project().duration(), sr * 30L);
        float w = Math.max(1, getWidth() - headerW);
        spp = clamp(d * 1.08 / w, 2, 24000);
        viewStart = 0;
        invalidate();
    }

    /** Keep the playhead on screen while playing or recording. */
    public void follow(long pos) {
        if (touching || getWidth() == 0) return;
        float x = xOf(pos);
        double hold = visibleSpan() * 0.6;
        // The playhead walks to a bit past the middle, then stays there while the sound glides under it.
        if (x < headerW || x > getWidth()) viewStart = Math.max(0, pos - visibleSpan() * 0.2);
        else if (pos - viewStart > hold) {
            double gap = pos - hold - viewStart;
            // Catch up softly when the playhead starts further right than that.
            viewStart += gap < spp * Theme.dpf(getContext(), 6) ? gap : gap * 0.12;
        }
        invalidate();
    }

    public void ensureVisible(long pos) {
        float x = xOf(pos);
        if (x < headerW || x > getWidth()) viewStart = Math.max(0, pos - visibleSpan() * 0.3);
        invalidate();
    }

    public void ensureTrackVisible(int i) {
        float top = laneTop(i);
        if (top < rulerH) scrollY += top - rulerH;
        else if (top + laneH > getHeight()) scrollY += top + laneH - getHeight();
        scrollY = (float) clamp(scrollY, 0, maxScrollY());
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
        if (scroller.computeScrollOffset()) {
            viewStart = Math.max(0, scroller.getCurrX() * spp);
            scrollY = (float) clamp(scroller.getCurrY(), 0, maxScrollY());
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        Project p = host.project();
        AudioEngine eng = host.engine();
        int w = getWidth(), h = getHeight();
        scrollY = (float) clamp(scrollY, 0, maxScrollY());
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.BG);
        c.drawRect(0, 0, w, h, paint);

        String recTrack = eng.recordingTrackId();
        // Lanes and clips
        for (int i = 0; i < p.tracks.size(); i++) {
            Track t = p.tracks.get(i);
            float top = laneTop(i);
            if (top > h || top + laneH < rulerH) continue;
            paint.setColor(i == selectedTrack ? 0xFF15151F : (i % 2 == 0 ? 0xFF0E0E15 : 0xFF0C0C12));
            c.drawRect(headerW, top, w, top + laneH, paint);
            paint.setColor(Theme.STROKE);
            c.drawRect(headerW, top + laneH - 1, w, top + laneH, paint);
            int color = Theme.trackColor(i);
            boolean audible = p.audible(t);
            if (mode == Mode.REORDER && (i == roFrom || i == roTo)) {
                drawReorderLane(c, t, i, top, color);
                continue;
            }
            for (Clip cl : t.clips) {
                if (dragClip != null && cl.id.equals(dragClip.id)) {
                    drawClip(c, cl, top, color, false, 0.25f);
                    continue;
                }
                drawClip(c, cl, top, color, cl.id.equals(selectedClipId) && i == selectedTrack, audible ? 1f : 0.45f);
            }
            // Looping tracks: show the repeats faintly up to the right edge.
            long loopLen = t.loopLength();
            if (loopLen > 0) {
                long k0 = Math.max(1, (long) Math.floor(viewStart / loopLen));
                for (long k = k0; xOf(k * loopLen) < w && k < k0 + 2000; k++) {
                    for (Clip cl : t.clips) {
                        Clip ghost = cl.copy();
                        ghost.start += k * loopLen;
                        drawClip(c, ghost, top, color, false, 0.4f);
                    }
                    paint.setColor(Theme.alpha(color, 0.8f));
                    float lx = xOf(k * loopLen);
                    if (lx > headerW) c.drawRect(lx - 1, top + Theme.dpf(getContext(), 4), lx + 1, top + laneH - Theme.dpf(getContext(), 4), paint);
                }
            }
            if (t.id.equals(recTrack)) drawRecording(c, eng, top);
        }
        // Clip being dragged
        if (dragClip != null) {
            int ti = mode == Mode.MOVE ? dragTrackTo : dragTrackFrom;
            drawClip(c, dragClip, laneTop(ti), Theme.trackColor(ti), true, 1f);
            if (mode == Mode.MOVE) drawMoveLabel(c, laneTop(ti));
        }
        // Tile being reordered, under the finger
        if (mode == Mode.REORDER) {
            Clip cl = p.tracks.get(roFrom).find(roId);
            if (cl != null) {
                int ti = roTo;
                float top = laneTop(ti) - Theme.dpf(getContext(), 6);
                drawTile(c, cl, roX - tileW / 2f, top, Theme.trackColor(roFrom), true);
            }
        }
        // Range selection
        if (hasRange() && selectedTrack >= 0 && selectedTrack < p.tracks.size()) {
            float x1 = Math.max(headerW, xOf(selA)), x2 = Math.min(w, xOf(selB));
            if (x2 > x1) {
                float top = laneTop(selectedTrack);
                paint.setColor(Theme.alpha(Theme.ACCENT2, 0.22f));
                c.drawRect(x1, top, x2, top + laneH, paint);
                paint.setColor(Theme.ACCENT2);
                c.drawRect(x1, top, x1 + Theme.dpf(getContext(), 1.5f), top + laneH, paint);
                c.drawRect(x2 - Theme.dpf(getContext(), 1.5f), top, x2, top + laneH, paint);
            }
        }
        // Add-track row
        float addTop = laneTop(p.tracks.size());
        if (addTop < h) {
            paint.setColor(0xFF0E0E15);
            c.drawRect(0, addTop, w, addTop + addH, paint);
            paint.setColor(Theme.TEXT2);
            Icons.draw(c, Icons.PLUS, headerW / 2f, addTop + addH / 2f, Theme.dpf(getContext(), 22), paint);
            text.setColor(Theme.TEXT2);
            text.setTextAlign(Paint.Align.LEFT);
            c.drawText("مسار جديد", headerW + Theme.dpf(getContext(), 12), addTop + addH / 2f + text.getTextSize() / 3f, text);
        }
        // Markers across the lanes
        paint.setColor(Theme.alpha(Theme.AMBER, 0.55f));
        for (com.mohammed.audiostudio.model.Marker m : p.markers) {
            float mx = xOf(m.pos);
            if (mx < headerW || mx > w) continue;
            for (float y = rulerH; y < h; y += Theme.dpf(getContext(), 8))
                c.drawRect(mx, y, mx + Theme.dpf(getContext(), 1.5f), Math.min(h, y + Theme.dpf(getContext(), 4)), paint);
        }
        drawHeaders(c, p, recTrack);
        drawRuler(c, w);
        // Playhead
        long pos = eng.position();
        float px = xOf(pos);
        if (px >= headerW && px <= w) {
            int phColor = eng.state() == AudioEngine.State.RECORDING ? Theme.RED : Theme.TEXT;
            paint.setColor(phColor);
            float lw = Theme.dpf(getContext(), mode == Mode.SCRUB ? 1.5f : 1f);
            c.drawRect(px - lw, rulerH, px + lw, h, paint);
            // Grab knob at the bottom of the timeline
            float kr = Theme.dpf(getContext(), mode == Mode.SCRUB ? 13 : 10);
            float ky = h - kr - Theme.dpf(getContext(), 8);
            paint.setColor(Theme.alpha(phColor, 0.25f));
            c.drawCircle(px, ky, kr + Theme.dpf(getContext(), 5), paint);
            paint.setColor(phColor);
            c.drawCircle(px, ky, kr, paint);
            paint.setColor(Theme.BG);
            float ar = kr * 0.45f;
            path.reset();
            path.moveTo(px - ar * 0.3f, ky - ar); path.lineTo(px - ar * 1.2f, ky); path.lineTo(px - ar * 0.3f, ky + ar); path.close();
            c.drawPath(path, paint);
            path.reset();
            path.moveTo(px + ar * 0.3f, ky - ar); path.lineTo(px + ar * 1.2f, ky); path.lineTo(px + ar * 0.3f, ky + ar); path.close();
            c.drawPath(path, paint);
            paint.setColor(phColor);
            path.reset();
            float s = Theme.dpf(getContext(), 7);
            path.moveTo(px - s, 0);
            path.lineTo(px + s, 0);
            path.lineTo(px + s, rulerH - s);
            path.lineTo(px, rulerH);
            path.lineTo(px - s, rulerH - s);
            path.close();
            c.drawPath(path, paint);
        }
    }

    /** A lane during reordering: its clips as equal tiles, with a free slot where the tile will land. */
    private void drawReorderLane(Canvas c, Track t, int lane, float top, int color) {
        int k = 0;
        for (Clip cl : t.clips) {
            if (lane == roFrom && cl.id.equals(roId)) continue;
            if (lane == roTo && k == roIndex) k++;
            drawTile(c, cl, roX0 + k * (tileW + tileGap), top, color, false);
            k++;
        }
        if (lane == roTo) {
            // The landing slot
            float x = roX0 + roIndex * (tileW + tileGap), pad = Theme.dpf(getContext(), 5);
            r.set(x, top + pad, x + tileW, top + laneH - pad);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Theme.dpf(getContext(), 1.5f));
            paint.setColor(Theme.alpha(Theme.TEXT, 0.5f));
            c.drawRoundRect(r, Theme.dpf(getContext(), 8), Theme.dpf(getContext(), 8), paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    private void drawTile(Canvas c, Clip cl, float left, float top, int color, boolean lifted) {
        int w = getWidth();
        if (left + tileW < headerW || left > w) return;
        float pad = Theme.dpf(getContext(), 5);
        float y1 = top + pad, y2 = top + laneH - pad;
        float rad = Theme.dpf(getContext(), 8);
        c.save();
        c.clipRect(headerW, 0, w, getHeight());
        r.set(left, y1, left + tileW, y2);
        paint.setStyle(Paint.Style.FILL);
        if (lifted) {
            paint.setColor(0x66000000);
            r.offset(0, Theme.dpf(getContext(), 4));
            c.drawRoundRect(r, rad, rad, paint);
            r.offset(0, -Theme.dpf(getContext(), 4));
        }
        paint.setColor(lifted ? Theme.alpha(color, 0.45f) : Theme.alpha(color, 0.24f));
        c.drawRoundRect(r, rad, rad, paint);
        // Whole clip squeezed into the tile
        float[] pk = host.sources().peaks(cl.src);
        float mid = (y1 + y2) / 2f - Theme.dpf(getContext(), 5), half = (y2 - y1) / 2f - Theme.dpf(getContext(), 10);
        if (pk != null && cl.length > 0) {
            wave.setColor(Theme.alpha(color, 0.95f));
            float g = Dsp.dbToGain(cl.gainDb);
            int cols = (int) (tileW - Theme.dpf(getContext(), 8));
            float x0 = left + Theme.dpf(getContext(), 4);
            for (int x = 0; x < cols; x++) {
                long sa = cl.srcStart + cl.length * x / cols, sb = cl.srcStart + cl.length * (x + 1) / cols;
                int ba = (int) (sa / SourceWriter.PEAK_BLOCK), bb = (int) (sb / SourceWriter.PEAK_BLOCK);
                float m = 0f;
                for (int i = Math.max(0, ba); i <= bb && i < pk.length; i++) m = Math.max(m, pk[i]);
                float v = level(m * g) * half;
                c.drawLine(x0 + x, mid - v, x0 + x, mid + v + 1, wave);
            }
        }
        small.setColor(Theme.TEXT);
        small.setTextAlign(Paint.Align.CENTER);
        c.drawText(String.format(java.util.Locale.US, "%.1f ث", cl.length / (double) sr), left + tileW / 2f, y2 - Theme.dpf(getContext(), 5), small);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Theme.dpf(getContext(), lifted ? 2 : 1));
        paint.setColor(lifted ? Theme.TEXT : Theme.alpha(color, 0.6f));
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStyle(Paint.Style.FILL);
        c.restore();
    }

    /** While moving a clip freely: its start time and how far it moved. */
    private void drawMoveLabel(Canvas c, float top) {
        double delta = (dragClip.start - dragOrigStart) / (double) sr;
        String s = Theme.time(dragClip.start, sr, true) + String.format(java.util.Locale.US, "  (%+.1f ث)", delta);
        text.setTextAlign(Paint.Align.CENTER);
        float tw = text.measureText(s), padX = Theme.dpf(getContext(), 8);
        float cx = Math.max(headerW + tw / 2 + padX, Math.min(getWidth() - tw / 2 - padX, xOf(dragClip.start)));
        float cy = Math.max(rulerH + Theme.dpf(getContext(), 14), top - Theme.dpf(getContext(), 2));
        r.set(cx - tw / 2 - padX, cy - Theme.dpf(getContext(), 13), cx + tw / 2 + padX, cy + Theme.dpf(getContext(), 7));
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(snapped ? Theme.AMBER : Theme.TEXT);
        c.drawRoundRect(r, Theme.dpf(getContext(), 10), Theme.dpf(getContext(), 10), paint);
        text.setColor(Theme.BG);
        c.drawText(s, cx, cy + Theme.dpf(getContext(), 1), text);
        text.setColor(Theme.TEXT);
    }

    private void drawClip(Canvas c, Clip cl, float top, int color, boolean selected, float alpha) {
        float x1 = xOf(cl.start), x2 = xOf(cl.end());
        int w = getWidth();
        if (x2 < headerW || x1 > w) return;
        float pad = Theme.dpf(getContext(), 5);
        float y1 = top + pad, y2 = top + laneH - pad;
        float rad = Theme.dpf(getContext(), 7);
        r.set(x1, y1, Math.max(x1 + 2, x2), y2);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.alpha(color, 0.20f * alpha));
        c.save();
        c.clipRect(headerW, 0, w, getHeight());
        c.drawRoundRect(r, rad, rad, paint);

        // Waveform
        float mid = (y1 + y2) / 2f, half = (y2 - y1) / 2f - Theme.dpf(getContext(), 3);
        float g = Dsp.dbToGain(cl.gainDb);
        wave.setColor(Theme.alpha(color, 0.95f * alpha));
        float from = Math.max(x1, headerW), to = Math.min(x2, w);
        Sources src = host.sources();
        if (spp < SourceWriter.PEAK_BLOCK) {
            long s0 = cl.srcStart + (long) ((from - x1) * spp);
            int count = (int) Math.ceil((to - from) * spp) + 2;
            if (count > 0 && count < 2_000_000) {
                if (rawBuf.length < count) rawBuf = new float[count];
                src.read(cl.src, s0, rawBuf, 0, count);
                for (float x = from; x < to; x += 1f) {
                    int a = (int) ((x - from) * spp), b = Math.min(count, (int) ((x + 1 - from) * spp) + 1);
                    float pk = 0f;
                    for (int i = a; i < b; i++) pk = Math.max(pk, Math.abs(rawBuf[i]));
                    float v = level(pk * g * fade(cl, (long) ((x - x1) * spp))) * half;
                    c.drawLine(x, mid - v, x, mid + v + 1, wave);
                }
            }
        } else {
            float[] pk = src.peaks(cl.src);
            if (pk != null) {
                for (float x = from; x < to; x += 1f) {
                    long sa = cl.srcStart + (long) ((x - x1) * spp);
                    long sb = sa + (long) Math.max(1, spp);
                    int ba = (int) (sa / SourceWriter.PEAK_BLOCK), bb = (int) (sb / SourceWriter.PEAK_BLOCK);
                    float m = 0f;
                    for (int i = Math.max(0, ba); i <= bb && i < pk.length; i++) m = Math.max(m, pk[i]);
                    float v = level(m * g * fade(cl, (long) ((x - x1) * spp))) * half;
                    c.drawLine(x, mid - v, x, mid + v + 1, wave);
                }
            }
        }
        // Border
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(selected ? Theme.dpf(getContext(), 2) : Theme.dpf(getContext(), 1));
        paint.setColor(selected ? Theme.TEXT : Theme.alpha(color, 0.55f * alpha));
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStyle(Paint.Style.FILL);
        if (selected) {
            // Trim grips
            paint.setColor(Theme.TEXT);
            float gh = (y2 - y1) * 0.36f, gw = Theme.dpf(getContext(), 3.5f);
            r.set(x1 + gw, mid - gh / 2, x1 + gw * 2, mid + gh / 2);
            c.drawRoundRect(r, gw, gw, paint);
            r.set(x2 - gw * 2, mid - gh / 2, x2 - gw, mid + gh / 2);
            c.drawRoundRect(r, gw, gw, paint);
        }
        c.restore();
    }

    private void drawRecording(Canvas c, AudioEngine eng, float top) {
        String id = eng.recordingSourceId();
        if (id == null) return;
        long start = eng.recordingStart();
        long len = host.sources().length(id);
        float x1 = xOf(start), x2 = xOf(start + len);
        float pad = Theme.dpf(getContext(), 5);
        float y1 = top + pad, y2 = top + laneH - pad;
        r.set(x1, y1, Math.max(x1 + 2, x2), y2);
        c.save();
        c.clipRect(headerW, 0, getWidth(), getHeight());
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.alpha(Theme.RED, 0.22f));
        c.drawRoundRect(r, Theme.dpf(getContext(), 7), Theme.dpf(getContext(), 7), paint);
        float[] pk = host.sources().peaks(id);
        if (pk != null) {
            wave.setColor(Theme.RED);
            float mid = (y1 + y2) / 2f, half = (y2 - y1) / 2f - Theme.dpf(getContext(), 3);
            float from = Math.max(x1, headerW), to = Math.min(x2, getWidth());
            for (float x = from; x < to; x += 1f) {
                long sa = (long) ((x - x1) * spp);
                int ba = (int) (sa / SourceWriter.PEAK_BLOCK), bb = (int) ((sa + (long) Math.max(1, spp)) / SourceWriter.PEAK_BLOCK);
                float m = 0f;
                for (int i = Math.max(0, ba); i <= bb && i < pk.length; i++) m = Math.max(m, pk[i]);
                float v = level(m) * half;
                c.drawLine(x, mid - v, x, mid + v + 1, wave);
            }
        }
        c.restore();
    }

    private static float fade(Clip c, long k) {
        float g = 1f;
        if (c.fadeIn > Edits.EDGE_FADE && k < c.fadeIn) g *= Dsp.fadeCurve((float) k / c.fadeIn);
        long fromEnd = c.length - k;
        if (c.fadeOut > Edits.EDGE_FADE && fromEnd < c.fadeOut) g *= Dsp.fadeCurve((float) fromEnd / c.fadeOut);
        return g;
    }

    /** Peak to display height (0..1) on a 45 dB scale so quiet voice is still visible. */
    private static float level(float peak) {
        if (peak <= 1e-5f) return 0f;
        float db = Dsp.gainToDb(peak);
        return (float) clamp(1 + db / 45f, 0, 1);
    }

    private void drawHeaders(Canvas c, Project p, String recTrack) {
        int h = getHeight();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.SURFACE);
        c.drawRect(0, rulerH, headerW, Math.min(h, laneTop(p.tracks.size())), paint);
        float pad = Theme.dpf(getContext(), 8);
        float box = Theme.dpf(getContext(), 26);
        for (int i = 0; i < p.tracks.size(); i++) {
            Track t = p.tracks.get(i);
            float top = laneTop(i);
            if (top > h || top + laneH < rulerH) continue;
            int color = Theme.trackColor(i);
            paint.setColor(color);
            c.drawRect(0, top + 1, Theme.dpf(getContext(), i == selectedTrack ? 5 : 3), top + laneH - 1, paint);
            // Name (ellipsised)
            text.setColor(i == selectedTrack ? Theme.TEXT : Theme.TEXT2);
            text.setTextAlign(Paint.Align.LEFT);
            String name = t.name;
            float maxW = headerW - pad * 2 - (i == selectedTrack ? Theme.dpf(getContext(), 16) : 0);
            if (text.measureText(name) > maxW) {
                while (name.length() > 1 && text.measureText(name + "…") > maxW) name = name.substring(0, name.length() - 1);
                name = name + "…";
            }
            c.drawText(name, pad, top + pad + text.getTextSize(), text);
            if (t.loop || t.click) {
                small.setColor(Theme.alpha(color, 0.9f));
                small.setTextAlign(Paint.Align.LEFT);
                String tag = t.click ? "مترونوم" : "↻ يتكرر";
                if (t.bpm > 0) tag += "  " + Math.round(t.bpm * t.tempo);
                c.drawText(tag, pad, top + pad + text.getTextSize() + small.getTextSize() + Theme.dpf(getContext(), 4), small);
            }
            if (i == selectedTrack && !t.sfx) {
                paint.setColor(t.id.equals(recTrack) ? Theme.RED : Theme.ACCENT);
                Icons.draw(c, Icons.MIC, headerW - pad - Theme.dpf(getContext(), 7), top + pad + text.getTextSize() * 0.6f, Theme.dpf(getContext(), 15), paint);
            }
            // Mute / Solo boxes
            float by = top + laneH - pad - box;
            drawToggle(c, "M", pad, by, box, t.mute, Theme.AMBER);
            drawToggle(c, "S", pad + box + Theme.dpf(getContext(), 6), by, box, t.solo, Theme.GREEN);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Theme.STROKE);
            c.drawRect(0, top + laneH - 1, headerW, top + laneH, paint);
        }
        paint.setColor(Theme.STROKE);
        c.drawRect(headerW - 1, rulerH, headerW, Math.min(h, laneTop(p.tracks.size())), paint);
    }

    private void drawToggle(Canvas c, String label, float x, float y, float s, boolean on, int color) {
        r.set(x, y, x + s, y + s);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(on ? color : Theme.SURFACE2);
        float rad = Theme.dpf(getContext(), 6);
        c.drawRoundRect(r, rad, rad, paint);
        small.setColor(on ? Theme.BG : Theme.TEXT2);
        small.setTextAlign(Paint.Align.CENTER);
        small.setTypeface(Typeface.DEFAULT_BOLD);
        c.drawText(label, x + s / 2, y + s / 2 + small.getTextSize() / 3, small);
        small.setTypeface(Typeface.DEFAULT);
    }

    private void drawRuler(Canvas c, int w) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Theme.SURFACE);
        c.drawRect(0, 0, w, rulerH, paint);
        paint.setColor(Theme.STROKE);
        c.drawRect(0, rulerH - 1, w, rulerH, paint);
        // Tick spacing: pick a step that gives about 90 px between labels.
        double secPerPx = spp / sr;
        double[] steps = {0.1, 0.25, 0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300, 600};
        double step = steps[steps.length - 1];
        for (double s : steps) if (s / secPerPx >= Theme.dpf(getContext(), 80)) { step = s; break; }
        double t0 = Math.floor(viewStart / sr / step) * step;
        small.setColor(Theme.TEXT2);
        small.setTextAlign(Paint.Align.LEFT);
        c.save();
        c.clipRect(headerW, 0, w, rulerH);
        for (double t = t0; ; t += step) {
            float x = xOf(Math.round(t * sr));
            if (x > w) break;
            paint.setColor(Theme.TEXT3);
            c.drawRect(x, rulerH * 0.55f, x + 1, rulerH - 1, paint);
            float sub = (float) (step / secPerPx / 4);
            for (int k = 1; k < 4; k++) c.drawRect(x + sub * k, rulerH * 0.78f, x + sub * k + 1, rulerH - 1, paint);
            String label;
            long ts = Math.round(t * 10);
            if (step < 1) label = Theme.time(Math.round(t * sr), sr, true);
            else label = Theme.time(ts / 10 * sr, sr, false);
            c.drawText(label, x + Theme.dpf(getContext(), 3), rulerH * 0.5f, small);
        }
        // Marker flags
        for (com.mohammed.audiostudio.model.Marker m : host.project().markers) {
            float mx = xOf(m.pos);
            if (mx < headerW - 200 || mx > w) continue;
            String lab = m.label == null || m.label.isEmpty() ? "•" : (m.label.length() > 10 ? m.label.substring(0, 10) + "…" : m.label);
            small.setTextAlign(Paint.Align.LEFT);
            float tw = small.measureText(lab) + Theme.dpf(getContext(), 8);
            r.set(mx, Theme.dpf(getContext(), 2), mx + tw, rulerH * 0.52f);
            paint.setColor(Theme.AMBER);
            c.drawRoundRect(r, Theme.dpf(getContext(), 4), Theme.dpf(getContext(), 4), paint);
            small.setColor(Theme.BG);
            c.drawText(lab, mx + Theme.dpf(getContext(), 4), rulerH * 0.42f, small);
        }
        small.setColor(Theme.TEXT2);
        // Selection band and handles
        if (hasRange()) {
            float x1 = xOf(selA), x2 = xOf(selB);
            paint.setColor(Theme.alpha(Theme.ACCENT2, 0.35f));
            c.drawRect(x1, rulerH * 0.6f, x2, rulerH, paint);
            paint.setColor(Theme.ACCENT2);
            float hr = Theme.dpf(getContext(), 7);
            c.drawCircle(x1, rulerH - hr, hr, paint);
            c.drawCircle(x2, rulerH - hr, hr, paint);
        }
        c.restore();
        paint.setColor(Theme.SURFACE);
        c.drawRect(0, 0, headerW, rulerH, paint);
        small.setColor(Theme.TEXT3);
        small.setTextAlign(Paint.Align.CENTER);
        // Tap here to see the whole project again.
        float fw = Theme.dpf(getContext(), 34);
        r.set(headerW / 2 - fw, Theme.dpf(getContext(), 5), headerW / 2 + fw, rulerH - Theme.dpf(getContext(), 5));
        paint.setColor(Theme.SURFACE2);
        c.drawRoundRect(r, Theme.dpf(getContext(), 10), Theme.dpf(getContext(), 10), paint);
        small.setColor(Theme.TEXT2);
        c.drawText("عرض الكل", headerW / 2, rulerH / 2 + small.getTextSize() / 3, small);
    }

    // ------------------------------------------------------------------ touch

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaler.onTouchEvent(e);
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            touching = true;
            scroller.forceFinished(true);
            down(e.getX(), e.getY());
        }
        if (mode != Mode.ZOOM && e.getPointerCount() == 1) gestures.onTouchEvent(e);
        if (action == MotionEvent.ACTION_MOVE && mode != Mode.ZOOM && e.getPointerCount() == 1) move(e.getX(), e.getY());
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touching = false;
            up(action == MotionEvent.ACTION_CANCEL);
        }
        return true;
    }

    private boolean editable() { return !host.engine().isBusy(); }

    private Mode pending = Mode.NONE;

    private void down(float x, float y) {
        downX = lastX = x;
        downY = lastY = y;
        mode = Mode.NONE;
        pending = Mode.PAN;
        Project p = host.project();
        // The playhead can be grabbed anywhere along its line (and by its knob).
        float px = xOf(host.engine().position());
        if (x >= headerW && Math.abs(x - px) < Theme.dpf(getContext(), 22)
                && host.engine().state() != AudioEngine.State.RECORDING) {
            boolean nearHandle = hasRange() && y < rulerH
                    && (Math.abs(x - xOf(selA)) < Math.abs(x - px) || Math.abs(x - xOf(selB)) < Math.abs(x - px));
            if (!nearHandle) { pending = Mode.SCRUB; return; }
        }
        if (y < rulerH) {
            if (hasRange() && Math.abs(x - xOf(selA)) < edgeZone) pending = Mode.SEL_A;
            else if (hasRange() && Math.abs(x - xOf(selB)) < edgeZone) pending = Mode.SEL_B;
            else pending = Mode.SCRUB;
            return;
        }
        if (x < headerW) return;
        int ti = trackAt(y);
        if (ti < 0 || !editable()) return;
        Clip sel = selectedClip();
        if (sel != null && ti == selectedTrack) {
            float x1 = xOf(sel.start), x2 = xOf(sel.end());
            boolean narrow = x2 - x1 < edgeZone * 3;
            if (Math.abs(x - x1) < edgeZone && (!narrow || x < (x1 + x2) / 2)) pending = Mode.TRIM_L;
            else if (Math.abs(x - x2) < edgeZone) pending = Mode.TRIM_R;
            // Dragging the selected clip moves it to any time; a drag anywhere else scrolls.
            else if (x > x1 && x < x2) pending = Mode.MOVE;
        }
        // Range edges inside the lane also work as handles.
        if (pending == Mode.PAN && hasRange() && ti == selectedTrack) {
            if (Math.abs(x - xOf(selA)) < edgeZone) pending = Mode.SEL_A;
            else if (Math.abs(x - xOf(selB)) < edgeZone) pending = Mode.SEL_B;
        }
        if (selectMode && pending == Mode.PAN) pending = Mode.SELECT_START;
        if (p.tracks.isEmpty()) pending = Mode.PAN;
    }

    private void move(float x, float y) {
        if (mode == Mode.NONE) {
            if (Math.hypot(x - downX, y - downY) < touchSlop) return;
            mode = pending;
            if (mode == Mode.MOVE || mode == Mode.TRIM_L || mode == Mode.TRIM_R) startDrag();
            if (mode == Mode.SELECT_START) {
                int ti = trackAt(downY);
                if (ti < 0) { mode = Mode.PAN; }
                else {
                    selectedTrack = ti;
                    selectedClipId = null;
                    selA = selB = snap(sampleAt(downX), null);
                    mode = Mode.SELECT;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
            }
        }
        float dx = x - lastX, dy = y - lastY;
        lastX = x; lastY = y;
        switch (mode) {
            case PAN:
                viewStart = Math.max(0, viewStart - dx * spp);
                scrollY = (float) clamp(scrollY - dy, 0, maxScrollY());
                break;
            case SCRUB: {
                host.onScrub(sampleAt(x));
                break;
            }
            case SELECT:
            case SEL_B: {
                long s = snap(sampleAt(x), null);
                selB = s;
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
                roY = y;
                int ti = trackAt(y);
                if (ti >= 0) roTo = ti;
                float zone = Theme.dpf(getContext(), 36);
                if (x > getWidth() - zone) roX0 -= Theme.dpf(getContext(), 10);
                else if (x < headerW + zone) roX0 += Theme.dpf(getContext(), 10);
                int count = host.project().tracks.get(roTo).clips.size() - (roTo == roFrom ? 1 : 0);
                int idx = (int) Math.floor((x - roX0 + tileGap / 2f) / (tileW + tileGap));
                idx = Math.max(0, Math.min(count, idx));
                if (idx != roIndex) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                roIndex = idx;
                break;
            }
            case TRIM_L: {
                long s = snap(sampleAt(x), dragClip.id);
                Edits.trimStart(dragClip, s);
                break;
            }
            case TRIM_R: {
                long s = snap(sampleAt(x), dragClip.id);
                Edits.trimEnd(dragClip, s, host.sources().length(dragClip.src));
                break;
            }
            default:
                break;
        }
        edgeScroll(x);
        invalidate();
    }

    /** While dragging near the edges, scroll the view. */
    private void edgeScroll(float x) {
        if (mode != Mode.MOVE && mode != Mode.TRIM_L && mode != Mode.TRIM_R && mode != Mode.SELECT
                && mode != Mode.SEL_A && mode != Mode.SEL_B) return;
        float zone = Theme.dpf(getContext(), 28);
        if (x > getWidth() - zone) viewStart += spp * 8;
        else if (x < headerW + zone) viewStart = Math.max(0, viewStart - spp * 8);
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
        if (sel == null) { mode = Mode.PAN; return; }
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
        if (mode == Mode.SCRUB) host.onScrubEnd();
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
        if (y < rulerH) {
            if (x < headerW) { zoomToFit(); return; }
            com.mohammed.audiostudio.model.Marker hit = null;
            float best = Float.MAX_VALUE;
            float near = Theme.dpf(getContext(), 10), flag = Theme.dpf(getContext(), 60);
            for (com.mohammed.audiostudio.model.Marker m : p.markers) {
                float d = x - xOf(m.pos);
                boolean onFlag = y < rulerH * 0.6f && d >= -near && d <= flag;
                if ((onFlag || Math.abs(d) < near) && Math.abs(d) < best) { hit = m; best = Math.abs(d); }
            }
            if (hit != null) host.onMarkerTap(hit);
            else host.onSeek(sampleAt(x));
            return;
        }
        if (inAddRow(y)) {
            if (editable()) host.onAddTrack();
            return;
        }
        int ti = trackAt(y);
        if (ti < 0) return;
        if (x < headerW) {
            float pad = Theme.dpf(getContext(), 8), box = Theme.dpf(getContext(), 26);
            float by = laneTop(ti) + laneH - pad - box;
            Track t = p.tracks.get(ti);
            if (y >= by - pad && y <= by + box + pad) {
                if (x >= pad - 4 && x <= pad + box + 3) {
                    t.mute = !t.mute;
                    host.afterEdit(false);
                    invalidate();
                    return;
                }
                float sx = pad + box + Theme.dpf(getContext(), 6);
                if (x >= sx - 3 && x <= sx + box + 4) {
                    t.solo = !t.solo;
                    host.afterEdit(false);
                    invalidate();
                    return;
                }
            }
            if (selectedTrack == ti) host.onTrackMenu(ti);
            selectedTrack = ti;
            selectedClipId = null;
            clearRange();
            host.onSelectionChanged();
            invalidate();
            return;
        }
        long s = sampleAt(x);
        Clip hit = Edits.clipAt(p.tracks.get(ti), s);
        if (hasRange() && (s < selA || s > selB || ti != selectedTrack)) clearRange();
        selectedTrack = ti;
        selectedClipId = hit != null ? hit.id : null;
        host.onSeek(s);
        host.onSelectionChanged();
        invalidate();
    }

    private void longPress(float x, float y) {
        if (y < rulerH || x < headerW || !editable()) return;
        if (mode != Mode.NONE) return;
        int ti = trackAt(y);
        if (ti < 0) return;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        // Long press on a clip: all clips of the track shrink to tiles (CapCut style); drag the
        // tile left/right to change the order, or up/down to put it on another track.
        Track track = host.project().tracks.get(ti);
        Clip hit = Edits.clipAt(track, sampleAt(x));
        if (hit != null && !selectMode) {
            track.sort();
            selectedTrack = ti;
            selectedClipId = hit.id;
            clearRange();
            roId = hit.id;
            roFrom = roTo = ti;
            roOrigIndex = roIndex = track.clips.indexOf(hit);
            roX0 = x - (roIndex * (tileW + tileGap) + tileW / 2f);
            roX = x;
            roY = y;
            mode = Mode.REORDER;
            host.onSelectionChanged();
            invalidate();
            return;
        }
        // Long press on empty space starts a range selection.
        selectedTrack = ti;
        selectedClipId = null;
        selA = selB = snap(sampleAt(x), null);
        mode = Mode.SELECT;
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
