package com.mohammed.audiostudio.ui;

import android.app.Activity;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mohammed.audiostudio.model.Project;

/** The buttons under a WavePicker. Time runs left to right here, like on the wave. */
public final class WaveTools {
    private WaveTools() {}

    /** A left-to-right row for the buttons. */
    public static LinearLayout row(Activity a) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Theme.dp(a, 8), 0, 0);
        return row;
    }

    public static IconButton icon(Activity a, int icon, String what, Runnable click) {
        IconButton b = new IconButton(a, icon, null).background(Theme.SURFACE2).scale(0.42f);
        b.setContentDescription(what);
        if (click != null) b.setOnClickListener(v -> click.run());
        return b;
    }

    public static void add(LinearLayout row, View v) {
        int s = Theme.dp(row.getContext(), 44);
        row.addView(v, new LinearLayout.LayoutParams(s, s));
    }

    public static void space(LinearLayout row) { row.addView(new View(row.getContext()), new LinearLayout.LayoutParams(0, 1, 1f)); }

    public static TextView word(Activity a, String s, Runnable click) {
        TextView t = Theme.text(a, s, 13, Theme.TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Theme.dp(a, 14), 0, Theme.dp(a, 14), 0);
        t.setBackground(Theme.pressable(Theme.rounded(Theme.SURFACE2, Theme.dpf(a, 20)), Theme.dpf(a, 20)));
        t.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Theme.dp(a, 40));
        lp.setMarginStart(Theme.dp(a, 4));
        t.setLayoutParams(lp);
        return t;
    }

    /** Buttons that move each edge of the marked part by 20 ms; holding one keeps it moving. */
    public static View edges(Activity a, WavePicker w, Runnable changed) {
        LinearLayout row = row(a);
        for (int side = 0; side < 2; side++) {
            final boolean start = side == 0;
            String name = start ? "بداية العينة" : "نهاية العينة";
            add(row, holding(icon(a, Icons.LEFT, name + " لليسار", null), () -> w.nudge(start, -Project.SAMPLE_RATE / 50), changed));
            TextView t = Theme.text(a, start ? "البداية" : "النهاية", 12.5f, Theme.TEXT2, false);
            t.setGravity(Gravity.CENTER);
            row.addView(t, new LinearLayout.LayoutParams(Theme.dp(a, 48), ViewGroup.LayoutParams.WRAP_CONTENT));
            add(row, holding(icon(a, Icons.RIGHT, name + " لليمين", null), () -> w.nudge(start, Project.SAMPLE_RATE / 50), changed));
            if (start) space(row);
        }
        return row;
    }

    private static View holding(IconButton b, Runnable step, Runnable done) {
        final Runnable[] again = new Runnable[1];
        again[0] = () -> { step.run(); b.postDelayed(again[0], 55); };
        final boolean[] held = {false};
        b.setOnClickListener(v -> { if (!held[0]) step.run(); held[0] = false; if (done != null) done.run(); });
        b.setOnLongClickListener(v -> { held[0] = true; again[0].run(); return false; });
        b.setOnTouchListener((v, e) -> {
            int m = e.getActionMasked();
            if (m == MotionEvent.ACTION_DOWN) held[0] = false;
            if (m == MotionEvent.ACTION_UP || m == MotionEvent.ACTION_CANCEL) b.removeCallbacks(again[0]);
            return false;
        });
        return b;
    }
}
