package com.mohammed.audiostudio.ui;

import android.content.Context;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;

/**
 * The card of a bottom sheet. It follows the finger when pulled down and closes when it is let go
 * far enough or thrown. The pull may start anywhere, except on a list that can still scroll up.
 */
final class SheetCard extends LinearLayout {
    private final Runnable close;
    private final int slop;
    private final float dp;
    private float downX, downY, grabY;
    private boolean dragging, listFirst, closing;
    private VelocityTracker speed;

    SheetCard(Context c, Runnable close) {
        super(c);
        this.close = close;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        dp = Theme.dpf(c, 1);
    }

    /** Is there something under the finger that scrolls and is not at its top? */
    private static boolean scrollsUp(View v, float x, float y) {
        if (v.canScrollVertically(-1)) return true;
        if (!(v instanceof ViewGroup)) return false;
        ViewGroup g = (ViewGroup) v;
        for (int i = g.getChildCount() - 1; i >= 0; i--) {
            View k = g.getChildAt(i);
            float kx = x + g.getScrollX() - k.getLeft(), ky = y + g.getScrollY() - k.getTop();
            if (k.getVisibility() == VISIBLE && kx >= 0 && ky >= 0 && kx < k.getWidth() && ky < k.getHeight() && scrollsUp(k, kx, ky)) return true;
        }
        return false;
    }

    private void track(MotionEvent e) {
        if (speed == null) speed = VelocityTracker.obtain();
        // The card itself moves, so measure on the screen and not inside the card.
        MotionEvent r = MotionEvent.obtain(e);
        r.setLocation(e.getRawX(), e.getRawY());
        speed.addMovement(r);
        r.recycle();
    }

    private boolean startsDrag(MotionEvent e) {
        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
        if (listFirst || closing || dy < slop || dy < Math.abs(dx) * 1.2f) return false;
        animate().cancel();
        setAlpha(1f);
        dragging = true;
        grabY = e.getRawY() - getTranslationY();
        return true;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX();
                downY = e.getRawY();
                dragging = false;
                listFirst = scrollsUp(this, e.getX(), e.getY());
                if (speed != null) speed.clear();
                track(e);
                return false;
            case MotionEvent.ACTION_MOVE:
                track(e);
                return dragging || startsDrag(e);
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                return true;    // empty places of the card can be pulled too
            case MotionEvent.ACTION_MOVE:
                track(e);
                if (!dragging && !startsDrag(e)) return true;
                setTranslationY(Math.max(0, e.getRawY() - grabY));
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) release(e.getActionMasked() == MotionEvent.ACTION_UP);
                dragging = false;
                return true;
            default:
                return true;
        }
    }

    private void release(boolean lifted) {
        speed.computeCurrentVelocity(1000);
        float v = speed.getYVelocity(), y = getTranslationY();
        boolean far = y > Math.min(getHeight() * 0.3f, 130 * dp) && v > -300 * dp;
        if (lifted && (far || v > 900 * dp && y > 12 * dp)) {
            closing = true;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            float left = getHeight() - y;
            long ms = (long) Math.max(70, Math.min(200, left / Math.max(v, 1600 * dp) * 1000));
            animate().translationY(getHeight()).setDuration(ms).setInterpolator(new AccelerateInterpolator(0.7f)).withEndAction(close);
        } else {
            animate().translationY(0).setDuration(180).setInterpolator(new DecelerateInterpolator(1.6f));
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (speed != null) speed.recycle();
        speed = null;
    }
}
