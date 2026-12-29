package com.mohammed.audiostudio.ui;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** Small set of vector icons drawn in code so they look the same on every phone. */
public final class Icons {
    public static final int PLAY = 1, PAUSE = 2, RECORD = 3, STOP = 4, BACK = 5, UNDO = 6, REDO = 7,
            MORE = 8, TO_START = 9, REWIND = 10, FORWARD = 11, SPLIT = 12, DELETE = 13, WAND = 14,
            PLUS = 15, IMPORT = 16, EXPORT = 17, MIC = 18, CHECK = 19, CLOSE = 20, DUPLICATE = 21,
            VOLUME = 22, FADE = 23, GATE = 24, VOICE = 25, SETTINGS = 26, RIPPLE = 27, SILENCE = 28,
            TRACK = 29, LEVEL = 30, JOIN = 31, SFX = 32, NOTE = 33, MUTED = 34, BACK5 = 35, FWD5 = 36, SELECT = 37, FILM = 38,
            HEADPHONES = 39, TAKES = 40, LEFT = 41, RIGHT = 42, MINUS = 43, LOOP = 44;

    private static final Path path = new Path();
    private static final RectF rect = new RectF();

    private Icons() {}

    /** Draw icon centred at (cx, cy) inside a box of size s. Paint color is used as is. */
    public static void draw(Canvas c, int type, float cx, float cy, float s, Paint paint) {
        Paint p = new Paint(paint);
        p.setAntiAlias(true);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        float sw = s * 0.09f;
        p.setStrokeWidth(sw);
        float h = s / 2f;
        path.reset();
        switch (type) {
            case PLAY:
                fill(p);
                path.moveTo(cx - h * 0.45f, cy - h * 0.62f);
                path.lineTo(cx + h * 0.65f, cy);
                path.lineTo(cx - h * 0.45f, cy + h * 0.62f);
                path.close();
                c.drawPath(path, p);
                break;
            case PAUSE:
                fill(p);
                rect.set(cx - h * 0.5f, cy - h * 0.6f, cx - h * 0.15f, cy + h * 0.6f);
                c.drawRoundRect(rect, sw, sw, p);
                rect.set(cx + h * 0.15f, cy - h * 0.6f, cx + h * 0.5f, cy + h * 0.6f);
                c.drawRoundRect(rect, sw, sw, p);
                break;
            case RECORD:
                fill(p);
                c.drawCircle(cx, cy, h * 0.55f, p);
                break;
            case STOP:
                fill(p);
                rect.set(cx - h * 0.45f, cy - h * 0.45f, cx + h * 0.45f, cy + h * 0.45f);
                c.drawRoundRect(rect, sw * 1.2f, sw * 1.2f, p);
                break;
            case BACK: // arrow pointing right (back in a right-to-left interface)
                stroke(p);
                c.drawLine(cx - h * 0.6f, cy, cx + h * 0.6f, cy, p);
                path.moveTo(cx + h * 0.1f, cy - h * 0.5f);
                path.lineTo(cx + h * 0.6f, cy);
                path.lineTo(cx + h * 0.1f, cy + h * 0.5f);
                c.drawPath(path, p);
                break;
            case UNDO:
            case REDO: {
                stroke(p);
                float dir = type == UNDO ? 1 : -1;
                rect.set(cx - h * 0.55f, cy - h * 0.35f, cx + h * 0.55f, cy + h * 0.65f);
                c.save();
                if (type == REDO) c.scale(-1, 1, cx, cy);
                c.drawArc(rect, 180, 200, false, p);
                path.moveTo(cx - h * 0.85f, cy - h * 0.15f);
                path.lineTo(cx - h * 0.55f, cy + h * 0.2f);
                path.lineTo(cx - h * 0.2f, cy - h * 0.1f);
                c.drawPath(path, p);
                c.restore();
                if (dir == 0) c.drawPoint(cx, cy, p);
                break;
            }
            case MORE:
                fill(p);
                for (int i = -1; i <= 1; i++) c.drawCircle(cx, cy + i * h * 0.5f, sw * 0.9f, p);
                break;
            case TO_START:
                fill(p);
                rect.set(cx - h * 0.6f, cy - h * 0.55f, cx - h * 0.4f, cy + h * 0.55f);
                c.drawRoundRect(rect, sw / 2, sw / 2, p);
                path.moveTo(cx + h * 0.55f, cy - h * 0.55f);
                path.lineTo(cx - h * 0.3f, cy);
                path.lineTo(cx + h * 0.55f, cy + h * 0.55f);
                path.close();
                c.drawPath(path, p);
                break;
            case REWIND:
            case FORWARD: {
                fill(p);
                c.save();
                if (type == FORWARD) c.scale(-1, 1, cx, cy);
                for (int i = 0; i < 2; i++) {
                    float ox = i * h * 0.6f - h * 0.05f;
                    path.reset();
                    path.moveTo(cx + ox, cy - h * 0.45f);
                    path.lineTo(cx + ox - h * 0.6f, cy);
                    path.lineTo(cx + ox, cy + h * 0.45f);
                    path.close();
                    c.drawPath(path, p);
                }
                c.restore();
                break;
            }
            case SPLIT: // scissors
                stroke(p);
                c.drawCircle(cx - h * 0.45f, cy + h * 0.45f, h * 0.22f, p);
                c.drawCircle(cx + h * 0.45f, cy + h * 0.45f, h * 0.22f, p);
                c.drawLine(cx - h * 0.3f, cy + h * 0.28f, cx + h * 0.45f, cy - h * 0.65f, p);
                c.drawLine(cx + h * 0.3f, cy + h * 0.28f, cx - h * 0.45f, cy - h * 0.65f, p);
                break;
            case DELETE:
                stroke(p);
                c.drawLine(cx - h * 0.65f, cy - h * 0.45f, cx + h * 0.65f, cy - h * 0.45f, p);
                c.drawLine(cx - h * 0.2f, cy - h * 0.7f, cx + h * 0.2f, cy - h * 0.7f, p);
                path.moveTo(cx - h * 0.48f, cy - h * 0.35f);
                path.lineTo(cx - h * 0.38f, cy + h * 0.7f);
                path.lineTo(cx + h * 0.38f, cy + h * 0.7f);
                path.lineTo(cx + h * 0.48f, cy - h * 0.35f);
                c.drawPath(path, p);
                break;
            case WAND:
                fill(p);
                star(c, p, cx - h * 0.1f, cy + h * 0.1f, h * 0.62f);
                star(c, p, cx + h * 0.55f, cy - h * 0.55f, h * 0.28f);
                break;
            case PLUS:
                stroke(p);
                c.drawLine(cx - h * 0.6f, cy, cx + h * 0.6f, cy, p);
                c.drawLine(cx, cy - h * 0.6f, cx, cy + h * 0.6f, p);
                break;
            case IMPORT:
            case EXPORT: {
                stroke(p);
                path.moveTo(cx - h * 0.7f, cy + h * 0.15f);
                path.lineTo(cx - h * 0.7f, cy + h * 0.7f);
                path.lineTo(cx + h * 0.7f, cy + h * 0.7f);
                path.lineTo(cx + h * 0.7f, cy + h * 0.15f);
                c.drawPath(path, p);
                path.reset();
                c.drawLine(cx, cy - h * 0.7f, cx, cy + h * 0.3f, p);
                if (type == IMPORT) {
                    path.moveTo(cx - h * 0.35f, cy - h * 0.05f);
                    path.lineTo(cx, cy + h * 0.3f);
                    path.lineTo(cx + h * 0.35f, cy - h * 0.05f);
                } else {
                    path.moveTo(cx - h * 0.35f, cy - h * 0.35f);
                    path.lineTo(cx, cy - h * 0.7f);
                    path.lineTo(cx + h * 0.35f, cy - h * 0.35f);
                }
                c.drawPath(path, p);
                break;
            }
            case MIC:
                stroke(p);
                rect.set(cx - h * 0.25f, cy - h * 0.75f, cx + h * 0.25f, cy + h * 0.2f);
                c.drawRoundRect(rect, h * 0.25f, h * 0.25f, p);
                rect.set(cx - h * 0.5f, cy - h * 0.3f, cx + h * 0.5f, cy + h * 0.45f);
                c.drawArc(rect, 0, 180, false, p);
                c.drawLine(cx, cy + h * 0.45f, cx, cy + h * 0.75f, p);
                break;
            case CHECK:
                stroke(p);
                path.moveTo(cx - h * 0.55f, cy);
                path.lineTo(cx - h * 0.15f, cy + h * 0.4f);
                path.lineTo(cx + h * 0.6f, cy - h * 0.4f);
                c.drawPath(path, p);
                break;
            case CLOSE:
                stroke(p);
                c.drawLine(cx - h * 0.5f, cy - h * 0.5f, cx + h * 0.5f, cy + h * 0.5f, p);
                c.drawLine(cx + h * 0.5f, cy - h * 0.5f, cx - h * 0.5f, cy + h * 0.5f, p);
                break;
            case DUPLICATE:
                stroke(p);
                rect.set(cx - h * 0.65f, cy - h * 0.35f, cx + h * 0.25f, cy + h * 0.65f);
                c.drawRoundRect(rect, sw, sw, p);
                path.moveTo(cx - h * 0.35f, cy - h * 0.65f);
                path.lineTo(cx + h * 0.6f, cy - h * 0.65f);
                path.lineTo(cx + h * 0.6f, cy + h * 0.3f);
                c.drawPath(path, p);
                break;
            case VOLUME:
                fill(p);
                path.moveTo(cx - h * 0.75f, cy - h * 0.25f);
                path.lineTo(cx - h * 0.4f, cy - h * 0.25f);
                path.lineTo(cx, cy - h * 0.6f);
                path.lineTo(cx, cy + h * 0.6f);
                path.lineTo(cx - h * 0.4f, cy + h * 0.25f);
                path.lineTo(cx - h * 0.75f, cy + h * 0.25f);
                path.close();
                c.drawPath(path, p);
                stroke(p);
                rect.set(cx - h * 0.3f, cy - h * 0.35f, cx + h * 0.4f, cy + h * 0.35f);
                c.drawArc(rect, -50, 100, false, p);
                rect.set(cx - h * 0.45f, cy - h * 0.7f, cx + h * 0.75f, cy + h * 0.7f);
                c.drawArc(rect, -50, 100, false, p);
                break;
            case FADE:
                stroke(p);
                path.moveTo(cx - h * 0.7f, cy + h * 0.6f);
                path.quadTo(cx - h * 0.1f, cy + h * 0.5f, cx + h * 0.1f, cy - h * 0.1f);
                path.quadTo(cx + h * 0.3f, cy - h * 0.6f, cx + h * 0.7f, cy - h * 0.6f);
                c.drawPath(path, p);
                break;
            case GATE:
                stroke(p);
                path.moveTo(cx - h * 0.75f, cy + h * 0.4f);
                path.lineTo(cx - h * 0.35f, cy + h * 0.4f);
                path.lineTo(cx - h * 0.35f, cy - h * 0.45f);
                path.lineTo(cx + h * 0.35f, cy - h * 0.45f);
                path.lineTo(cx + h * 0.35f, cy + h * 0.4f);
                path.lineTo(cx + h * 0.75f, cy + h * 0.4f);
                c.drawPath(path, p);
                break;
            case VOICE:
            case LEVEL: {
                stroke(p);
                float[] hs = type == VOICE ? new float[]{0.3f, 0.7f, 1f, 0.55f, 0.35f} : new float[]{0.35f, 0.55f, 0.75f, 0.95f};
                int n = hs.length;
                float gap = s * 0.8f / (n - 1);
                for (int i = 0; i < n; i++) {
                    float x = cx - s * 0.4f + i * gap;
                    float hh = h * 0.7f * hs[i];
                    if (type == VOICE) c.drawLine(x, cy - hh, x, cy + hh, p);
                    else c.drawLine(x, cy + h * 0.6f, x, cy + h * 0.6f - 2 * hh, p);
                }
                break;
            }
            case SETTINGS:
                stroke(p);
                c.drawCircle(cx, cy, h * 0.28f, p);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    float x1 = cx + (float) Math.cos(a) * h * 0.5f, y1 = cy + (float) Math.sin(a) * h * 0.5f;
                    float x2 = cx + (float) Math.cos(a) * h * 0.75f, y2 = cy + (float) Math.sin(a) * h * 0.75f;
                    c.drawLine(x1, y1, x2, y2, p);
                }
                break;
            case RIPPLE:
                stroke(p);
                c.drawLine(cx - h * 0.7f, cy - h * 0.6f, cx - h * 0.7f, cy + h * 0.6f, p);
                c.drawLine(cx - h * 0.4f, cy, cx + h * 0.7f, cy, p);
                path.moveTo(cx - h * 0.05f, cy - h * 0.35f);
                path.lineTo(cx - h * 0.4f, cy);
                path.lineTo(cx - h * 0.05f, cy + h * 0.35f);
                c.drawPath(path, p);
                break;
            case SILENCE:
                stroke(p);
                c.drawLine(cx - h * 0.75f, cy, cx + h * 0.75f, cy, p);
                c.drawLine(cx - h * 0.75f, cy - h * 0.35f, cx - h * 0.75f, cy + h * 0.35f, p);
                c.drawLine(cx + h * 0.75f, cy - h * 0.35f, cx + h * 0.75f, cy + h * 0.35f, p);
                break;
            case NOTE:
                stroke(p);
                c.drawCircle(cx - h * 0.42f, cy + h * 0.5f, h * 0.22f, p);
                c.drawCircle(cx + h * 0.48f, cy + h * 0.34f, h * 0.22f, p);
                path.moveTo(cx - h * 0.2f, cy + h * 0.5f);
                path.lineTo(cx - h * 0.2f, cy - h * 0.5f);
                path.lineTo(cx + h * 0.7f, cy - h * 0.68f);
                path.lineTo(cx + h * 0.7f, cy + h * 0.34f);
                c.drawPath(path, p);
                break;
            case HEADPHONES:
                stroke(p);
                rect.set(cx - h * 0.68f, cy - h * 0.72f, cx + h * 0.68f, cy + h * 0.64f);
                c.drawArc(rect, 180, 180, false, p);
                fill(p);
                rect.set(cx - h * 0.78f, cy - h * 0.02f, cx - h * 0.4f, cy + h * 0.66f);
                c.drawRoundRect(rect, h * 0.14f, h * 0.14f, p);
                rect.set(cx + h * 0.4f, cy - h * 0.02f, cx + h * 0.78f, cy + h * 0.66f);
                c.drawRoundRect(rect, h * 0.14f, h * 0.14f, p);
                break;
            case LEFT:
            case RIGHT: {
                stroke(p);
                float d = type == LEFT ? -1 : 1;
                path.moveTo(cx - d * h * 0.22f, cy - h * 0.5f);
                path.lineTo(cx + d * h * 0.28f, cy);
                path.lineTo(cx - d * h * 0.22f, cy + h * 0.5f);
                c.drawPath(path, p);
                break;
            }
            case MINUS:
                stroke(p);
                c.drawLine(cx - h * 0.55f, cy, cx + h * 0.55f, cy, p);
                break;
            case LOOP:
                stroke(p);
                rect.set(cx - h * 0.6f, cy - h * 0.6f, cx + h * 0.6f, cy + h * 0.6f);
                c.drawArc(rect, -20, -290, false, p);
                path.moveTo(cx + h * 0.2f, cy - h * 0.16f);
                path.lineTo(cx + h * 0.58f, cy - h * 0.16f);
                path.lineTo(cx + h * 0.64f, cy - h * 0.56f);
                c.drawPath(path, p);
                break;
            case TAKES:
                stroke(p);
                rect.set(cx - h * 0.62f, cy - h * 0.05f, cx + h * 0.62f, cy + h * 0.62f);
                c.drawRoundRect(rect, h * 0.12f, h * 0.12f, p);
                c.drawLine(cx - h * 0.48f, cy - h * 0.28f, cx + h * 0.48f, cy - h * 0.28f, p);
                c.drawLine(cx - h * 0.32f, cy - h * 0.56f, cx + h * 0.32f, cy - h * 0.56f, p);
                break;
            case MUTED:
                fill(p);
                path.moveTo(cx - h * 0.75f, cy - h * 0.25f);
                path.lineTo(cx - h * 0.4f, cy - h * 0.25f);
                path.lineTo(cx, cy - h * 0.6f);
                path.lineTo(cx, cy + h * 0.6f);
                path.lineTo(cx - h * 0.4f, cy + h * 0.25f);
                path.lineTo(cx - h * 0.75f, cy + h * 0.25f);
                path.close();
                c.drawPath(path, p);
                stroke(p);
                c.drawLine(cx + h * 0.3f, cy - h * 0.22f, cx + h * 0.74f, cy + h * 0.22f, p);
                c.drawLine(cx + h * 0.74f, cy - h * 0.22f, cx + h * 0.3f, cy + h * 0.22f, p);
                break;
            case BACK5:
            case FWD5: {
                stroke(p);
                boolean back = type == BACK5;
                float q = back ? 1 : -1, rr = h * 0.72f;
                rect.set(cx - rr, cy - rr, cx + rr, cy + rr);
                c.drawArc(rect, back ? -90 : -90, back ? 290 : -290, false, p);
                path.moveTo(cx + q * h * 0.22f, cy - rr - h * 0.26f);
                path.lineTo(cx - q * h * 0.06f, cy - rr);
                path.lineTo(cx + q * h * 0.22f, cy - rr + h * 0.26f);
                c.drawPath(path, p);
                fill(p);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(h * 0.78f);
                p.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
                c.drawText("5", cx, cy + h * 0.28f, p);
                break;
            }
            case SELECT: // a part between two marks
                stroke(p);
                path.moveTo(cx - h * 0.35f, cy - h * 0.65f);
                path.lineTo(cx - h * 0.68f, cy - h * 0.65f);
                path.lineTo(cx - h * 0.68f, cy + h * 0.65f);
                path.lineTo(cx - h * 0.35f, cy + h * 0.65f);
                path.moveTo(cx + h * 0.35f, cy - h * 0.65f);
                path.lineTo(cx + h * 0.68f, cy - h * 0.65f);
                path.lineTo(cx + h * 0.68f, cy + h * 0.65f);
                path.lineTo(cx + h * 0.35f, cy + h * 0.65f);
                c.drawPath(path, p);
                c.drawLine(cx - h * 0.2f, cy - h * 0.16f, cx - h * 0.2f, cy + h * 0.16f, p);
                c.drawLine(cx, cy - h * 0.34f, cx, cy + h * 0.34f, p);
                c.drawLine(cx + h * 0.2f, cy - h * 0.16f, cx + h * 0.2f, cy + h * 0.16f, p);
                break;
            case FILM:
                stroke(p);
                rect.set(cx - h * 0.75f, cy - h * 0.55f, cx + h * 0.75f, cy + h * 0.55f);
                c.drawRoundRect(rect, h * 0.2f, h * 0.2f, p);
                fill(p);
                path.moveTo(cx - h * 0.18f, cy - h * 0.27f);
                path.lineTo(cx + h * 0.3f, cy);
                path.lineTo(cx - h * 0.18f, cy + h * 0.27f);
                path.close();
                c.drawPath(path, p);
                break;
            case JOIN: // two pieces pushed into one
                stroke(p);
                c.drawLine(cx, cy - h * 0.65f, cx, cy + h * 0.65f, p);
                c.drawLine(cx - h * 0.85f, cy, cx - h * 0.28f, cy, p);
                c.drawLine(cx + h * 0.85f, cy, cx + h * 0.28f, cy, p);
                path.moveTo(cx - h * 0.5f, cy - h * 0.25f);
                path.lineTo(cx - h * 0.25f, cy);
                path.lineTo(cx - h * 0.5f, cy + h * 0.25f);
                path.moveTo(cx + h * 0.5f, cy - h * 0.25f);
                path.lineTo(cx + h * 0.25f, cy);
                path.lineTo(cx + h * 0.5f, cy + h * 0.25f);
                c.drawPath(path, p);
                break;
            case SFX: // bell
                stroke(p);
                path.moveTo(cx - h * 0.65f, cy + h * 0.38f);
                path.quadTo(cx - h * 0.42f, cy + h * 0.2f, cx - h * 0.42f, cy - h * 0.12f);
                path.quadTo(cx - h * 0.4f, cy - h * 0.62f, cx, cy - h * 0.62f);
                path.quadTo(cx + h * 0.4f, cy - h * 0.62f, cx + h * 0.42f, cy - h * 0.12f);
                path.quadTo(cx + h * 0.42f, cy + h * 0.2f, cx + h * 0.65f, cy + h * 0.38f);
                path.close();
                c.drawPath(path, p);
                c.drawLine(cx - h * 0.15f, cy + h * 0.66f, cx + h * 0.15f, cy + h * 0.66f, p);
                break;
            case TRACK:
                stroke(p);
                for (int i = -1; i <= 1; i++) c.drawLine(cx - h * 0.65f, cy + i * h * 0.45f, cx + h * 0.65f, cy + i * h * 0.45f, p);
                break;
            default:
                break;
        }
    }

    private static void star(Canvas c, Paint p, float cx, float cy, float r) {
        Path s = new Path();
        s.moveTo(cx, cy - r);
        s.quadTo(cx, cy, cx + r, cy);
        s.quadTo(cx, cy, cx, cy + r);
        s.quadTo(cx, cy, cx - r, cy);
        s.quadTo(cx, cy, cx, cy - r);
        s.close();
        c.drawPath(s, p);
    }

    private static void fill(Paint p) { p.setStyle(Paint.Style.FILL); }

    private static void stroke(Paint p) { p.setStyle(Paint.Style.STROKE); }
}
