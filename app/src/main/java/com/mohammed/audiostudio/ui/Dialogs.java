package com.mohammed.audiostudio.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Dark, rounded dialogs and sheets built in code. */
public final class Dialogs {
    private Dialogs() {}

    public static void toast(Activity a, String msg) {
        Toast.makeText(a, msg, msg.length() > 40 ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
    }

    /** A centred card with a title, content and up to two buttons. Returns the dialog (already shown). */
    public static Dialog panel(Activity a, String title, View content, String ok, Runnable onOk,
                               String secondary, Runnable onSecondary) {
        Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int pad = Theme.dp(a, 20);
        card.setPadding(pad, pad, pad, Theme.dp(a, 14));
        card.setBackground(Theme.rounded(Theme.SURFACE, Theme.dpf(a, 22)));
        if (title != null) {
            TextView t = Theme.text(a, title, 19, Theme.TEXT, true);
            t.setPadding(0, 0, 0, Theme.dp(a, 12));
            card.addView(t);
        }
        if (content != null) {
            ScrollView sv = new ScrollView(a);
            sv.addView(content);
            card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        buttons.setPadding(0, Theme.dp(a, 14), 0, 0);
        if (secondary != null) buttons.addView(button(a, secondary, false, () -> {
            if (onSecondary != null) onSecondary.run(); else d.dismiss();
        }));
        if (ok != null) {
            View b = button(a, ok, true, () -> { d.dismiss(); if (onOk != null) onOk.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(Theme.dp(a, 10));
            buttons.addView(b, lp);
        }
        card.addView(buttons);
        FrameLayout wrap = new FrameLayout(a);
        int m = Theme.dp(a, 18);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(m, m, m, m);
        lp.gravity = Gravity.CENTER;
        wrap.addView(card, lp);
        d.setContentView(wrap);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setDimAmount(0.6f);
            w.setWindowAnimations(0);
        }
        d.show();
        card.setScaleX(0.96f);
        card.setScaleY(0.96f);
        card.setAlpha(0f);
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).setInterpolator(new android.view.animation.DecelerateInterpolator());
        return d;
    }

    /** A scroll area that never gets taller than a part of the screen. */
    private static final class LimitedScroll extends ScrollView {
        private final int max;

        LimitedScroll(Activity a, int max) {
            super(a);
            this.max = max;
            setVerticalFadingEdgeEnabled(true);
            setFadingEdgeLength(Theme.dp(a, 22));
        }

        @Override protected void onMeasure(int w, int h) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
        }
    }

    /**
     * A tool panel that comes up from the bottom and leaves the waveform in view.
     * @param status small text next to the title, or null
     * @param lead   shown at the start of the bottom row (listening buttons), or null
     */
    public static Dialog dock(Activity a, String title, TextView status, View content, View lead,
                              String ok, Runnable onOk, String second, Runnable onSecond) {
        return dock(a, title, status, content, lead, ok, onOk, second, onSecond, 0.37f);
    }

    /** @param share how much of the screen height the content may take before it scrolls */
    public static Dialog dock(Activity a, String title, TextView status, View content, View lead,
                              String ok, Runnable onOk, String second, Runnable onSecond, float share) {
        Dialog d = new Dialog(a);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Theme.text(a, title, 18, Theme.TEXT, true));
        if (status != null) {
            status.setPadding(0, 0, Theme.dp(a, 10), 0);
            status.setSingleLine(true);
            head.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        } else head.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
        IconButton x = new IconButton(a, Icons.CLOSE, null).color(Theme.TEXT2).scale(0.42f);
        x.setContentDescription("إغلاق");
        x.setOnClickListener(v -> d.dismiss());
        head.addView(x, new LinearLayout.LayoutParams(Theme.dp(a, 42), Theme.dp(a, 42)));
        box.addView(head);
        ScrollView sv = new LimitedScroll(a, Math.round(a.getResources().getDisplayMetrics().heightPixels * share));
        sv.addView(content);
        box.addView(sv);
        LinearLayout foot = new LinearLayout(a);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(0, Theme.dp(a, 14), 0, 0);
        if (lead != null) foot.addView(lead);
        if (second != null) {
            TextView s = pill(a, second, false, onSecond);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Theme.dp(a, 48));
            foot.addView(s, lp);
        }
        if (ok != null) {
            TextView o = pill(a, ok, true, () -> { d.dismiss(); if (onOk != null) onOk.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Theme.dp(a, 48), 1f);
            if (lead != null || second != null) lp.setMarginStart(Theme.dp(a, 10));
            foot.addView(o, lp);
        }
        box.addView(foot);
        showSheet(a, d, null, box, false);
        Window w = d.getWindow();
        if (w != null) w.setDimAmount(0.18f);
        return d;
    }

    /** A fully round button for the bottom of a docked panel. */
    public static TextView pill(Activity a, String label, boolean primary, Runnable onClick) {
        TextView b = button(a, label, primary, onClick);
        b.setSingleLine(true);
        b.setPadding(Theme.dp(a, 20), 0, Theme.dp(a, 20), 0);
        b.setBackground(Theme.pressable(Theme.rounded(primary ? Theme.ACCENT : Theme.SURFACE2, Theme.dpf(a, 24)), Theme.dpf(a, 24)));
        return b;
    }

    public static TextView button(Activity a, String label, boolean primary, Runnable onClick) {
        TextView b = Theme.text(a, label, 15, primary ? Color.WHITE : Theme.TEXT, true);
        b.setGravity(Gravity.CENTER);
        int ph = Theme.dp(a, 20), pv = Theme.dp(a, 11);
        b.setPadding(ph, pv, ph, pv);
        b.setMinWidth(Theme.dp(a, 88));
        b.setBackground(Theme.pressable(Theme.rounded(primary ? Theme.ACCENT : Theme.SURFACE2, Theme.dpf(a, 14)), Theme.dpf(a, 14)));
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    public static void message(Activity a, String title, String msg) {
        TextView t = Theme.text(a, msg, 15, Theme.TEXT2, false);
        t.setLineSpacing(0, 1.25f);
        panel(a, title, t, "تمام", null, null, null);
    }

    public static void confirm(Activity a, String title, String msg, String ok, Runnable onOk) {
        TextView t = Theme.text(a, msg, 15, Theme.TEXT2, false);
        t.setLineSpacing(0, 1.25f);
        final Dialog[] d = new Dialog[1];
        d[0] = panel(a, title, t, ok, onOk, "إلغاء", () -> d[0].dismiss());
    }

    public static void input(Activity a, String title, String initial, Consumer<String> onOk) {
        EditText e = new EditText(a);
        e.setText(initial);
        e.setSelectAllOnFocus(true);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setTextColor(Theme.TEXT);
        e.setHintTextColor(Theme.TEXT3);
        e.setBackground(Theme.rounded(Theme.SURFACE2, Theme.dpf(a, 12)));
        int p = Theme.dp(a, 12);
        e.setPadding(p, p, p, p);
        final Dialog[] d = new Dialog[1];
        d[0] = panel(a, title, e, "حفظ", () -> {
            String s = e.getText().toString().trim();
            if (!s.isEmpty()) onOk.accept(s);
        }, "إلغاء", () -> d[0].dismiss());
        e.requestFocus();
        Window w = d[0].getWindow();
        if (w != null) w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
    }

    /** Progress card. update() may be called from any thread. */
    public static final class ProgressCard {
        private final Activity a;
        private final Dialog d;
        private final ProgressBar bar;
        private final TextView pct;

        ProgressCard(Activity a, Dialog d, ProgressBar bar, TextView pct) {
            this.a = a; this.d = d; this.bar = bar; this.pct = pct;
        }

        private volatile int shown = -1;

        public void update(float f) {
            // Only touch the screen when the percent changes (work loops call this very often).
            final int v = Math.round(Math.max(0, Math.min(1, f)) * 1000) / 10 * 10;
            if (v == shown) return;
            shown = v;
            a.runOnUiThread(() -> {
                bar.setProgress(v);
                pct.setText(String.format(Locale.US, "%d%%", v / 10));
            });
        }

        public void dismiss() { a.runOnUiThread(() -> { if (d.isShowing()) d.dismiss(); }); }
    }

    public static ProgressCard progress(Activity a, String title, Runnable onCancel) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.ACCENT));
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(a, 16)));
        TextView pct = Theme.text(a, "0%", 13, Theme.TEXT2, false);
        pct.setPadding(0, Theme.dp(a, 6), 0, 0);
        box.addView(pct);
        final Dialog[] d = new Dialog[1];
        d[0] = panel(a, title, box, null, null, onCancel != null ? "إلغاء" : null, () -> {
            if (onCancel != null) onCancel.run();
            d[0].dismiss();
        });
        d[0].setCancelable(false);
        return new ProgressCard(a, d[0], bar, pct);
    }

    // ------------------------------------------------------------------ sheet

    public static final class Item {
        final int icon;
        final String title, subtitle;
        final Runnable action;
        final int color;

        public Item(int icon, int color, String title, String subtitle, Runnable action) {
            this.icon = icon; this.color = color; this.title = title; this.subtitle = subtitle; this.action = action;
        }

        /** A small section title inside a sheet. */
        public static Item header(String title) { return new Item(0, 0, title, null, null); }
    }

    /** Bottom sheet with large, clear rows. */
    public static Dialog sheet(Activity a, String title, List<Item> items) {
        Dialog d = new Dialog(a);
        ScrollView sv = new ScrollView(a);
        sv.addView(rows(a, items, d));
        showSheet(a, d, title, sv, false);
        return d;
    }

    /**
     * Bottom sheet with tabs. The sheet keeps its height when the tab changes, so nothing jumps.
     * @param onTab told which tab is open (to open the same one next time), or null
     */
    public static Dialog tabs(Activity a, String title, String[] names, List<List<Item>> pages, int open, Consumer<Integer> onTab) {
        Dialog d = new Dialog(a);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = new ScrollView(a);
        int start = Math.max(0, Math.min(names.length - 1, open));
        Consumer<Integer> show = i -> {
            sv.removeAllViews();
            sv.addView(rows(a, pages.get(i), d));
            sv.scrollTo(0, 0);
            if (onTab != null) onTab.accept(i);
        };
        box.addView(tabRow(a, names, start, show));
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        show.accept(start);
        showSheet(a, d, title, box, true);
        return d;
    }

    /** A row of tabs that scrolls sideways when it does not fit. */
    public static View tabRow(Activity a, String[] names, int selected, Consumer<Integer> onPick) {
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(chips(a, names, selected, onPick));
        hs.setPadding(0, 0, 0, Theme.dp(a, 12));
        return hs;
    }

    private static View rows(Activity a, List<Item> items, Dialog d) {
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        for (Item it : items) {
            if (it.action == null) {
                TextView h = Theme.text(a, it.title, 13, Theme.TEXT3, true);
                h.setPadding(0, Theme.dp(a, 10), Theme.dp(a, 6), Theme.dp(a, 6));
                list.addView(h);
                continue;
            }
            list.addView(row(a, it, () -> { d.dismiss(); it.action.run(); }));
        }
        return list;
    }

    /** Show content as a bottom sheet that slides up. tall = a fixed part of the screen height. */
    public static void showSheet(Activity a, Dialog d, String title, View content, boolean tall) {
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new SheetCard(a, () -> { if (d.isShowing()) d.dismiss(); });
        card.setOrientation(LinearLayout.VERTICAL);
        card.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int pad = Theme.dp(a, 16);
        card.setPadding(pad, Theme.dp(a, 10), pad, Theme.dp(a, 22));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Theme.SURFACE);
        float rr = Theme.dpf(a, 28);
        bg.setCornerRadii(new float[]{rr, rr, rr, rr, 0, 0, 0, 0});
        card.setBackground(bg);
        View grab = new View(a);
        grab.setBackground(Theme.rounded(Theme.TEXT3, Theme.dpf(a, 3)));
        grab.setContentDescription("اسحب لتحت للإغلاق");
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(Theme.dp(a, 40), Theme.dp(a, 5));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        glp.bottomMargin = Theme.dp(a, 12);
        card.addView(grab, glp);
        if (title != null) {
            TextView t = Theme.text(a, title, 18, Theme.TEXT, true);
            t.setPadding(0, 0, Theme.dp(a, 4), Theme.dp(a, 8));
            card.addView(t);
        }
        if (tall) card.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.round(a.getResources().getDisplayMetrics().heightPixels * 0.56f)));
        else card.addView(content);
        d.setContentView(card);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.setNavigationBarColor(Theme.SURFACE);
            w.setDimAmount(0.55f);
            w.setWindowAnimations(0);
        }
        d.show();
        card.setTranslationY(Theme.dpf(a, 90));
        card.setAlpha(0f);
        card.animate().translationY(0).alpha(1f).setDuration(190).setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f));
    }

    private static View row(Activity a, Item it, Runnable click) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int p = Theme.dp(a, 10);
        row.setPadding(p, p, p, p);
        row.setBackground(Theme.pressable(Theme.rounded(Theme.SURFACE2, Theme.dpf(a, 16)), Theme.dpf(a, 16)));
        IconButton icon = new IconButton(a, it.icon, null).color(it.color).background(Theme.alpha(it.color, 0.16f)).scale(0.5f);
        icon.setClickable(false);
        row.addView(icon, new LinearLayout.LayoutParams(Theme.dp(a, 46), Theme.dp(a, 46)));
        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(0, 0, Theme.dp(a, 12), 0);
        texts.addView(Theme.text(a, it.title, 16, Theme.TEXT, true));
        if (it.subtitle != null) texts.addView(Theme.text(a, it.subtitle, 12.5f, Theme.TEXT2, false));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Theme.dp(a, 8);
        row.setLayoutParams(lp);
        return row;
    }

    // ------------------------------------------------------------------ controls

    /** A labelled slider mapping 0..steps to [min, max]. */
    public static final class Slider {
        public final LinearLayout view;
        private final SeekBar bar;
        private final TextView value;
        private final float min, max;
        private final int steps;
        private final java.util.function.Function<Float, String> fmt;
        private Runnable onChange;

        public Slider(Activity a, String label, float min, float max, int steps, float initial,
                      java.util.function.Function<Float, String> fmt) {
            this.min = min; this.max = max; this.steps = steps; this.fmt = fmt;
            view = new LinearLayout(a);
            view.setOrientation(LinearLayout.VERTICAL);
            view.setPadding(0, Theme.dp(a, 6), 0, Theme.dp(a, 6));
            LinearLayout top = new LinearLayout(a);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.addView(Theme.text(a, label, 14, Theme.TEXT, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            value = Theme.text(a, "", 14, Theme.ACCENT2, true);
            top.addView(value);
            view.addView(top);
            bar = new SeekBar(a);
            bar.setMax(steps);
            bar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.ACCENT));
            bar.setThumbTintList(android.content.res.ColorStateList.valueOf(Theme.TEXT));
            bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Theme.STROKE));
            view.addView(bar);
            set(initial);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                    value.setText(fmt.apply(get()));
                    if (user && onChange != null) onChange.run();
                }
                @Override public void onStartTrackingTouch(SeekBar s) { }
                @Override public void onStopTrackingTouch(SeekBar s) { }
            });
        }

        public float get() { return min + (max - min) * bar.getProgress() / steps; }

        public void set(float v) {
            int p = Math.round((v - min) / (max - min) * steps);
            bar.setProgress(Math.max(0, Math.min(steps, p)));
            value.setText(fmt.apply(get()));
        }

        public void onChange(Runnable r) { onChange = r; }
    }

    /** Row of selectable chips. Returns the container; the callback gets the chosen index. */
    public static LinearLayout chips(Activity a, String[] labels, int selected, Consumer<Integer> onPick) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] views = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView c = Theme.text(a, labels[i], 13.5f, Theme.TEXT, true);
            c.setGravity(Gravity.CENTER);
            int ph = Theme.dp(a, 12), pv = Theme.dp(a, 8);
            c.setPadding(ph, pv, ph, pv);
            views[i] = c;
            c.setOnClickListener(v -> {
                for (int k = 0; k < views.length; k++) styleChip(a, views[k], k == idx);
                v.requestRectangleOnScreen(new android.graphics.Rect(0, 0, v.getWidth(), v.getHeight()));
                onPick.accept(idx);
            });
            styleChip(a, c, i == selected);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(Theme.dp(a, 8));
            row.addView(c, lp);
        }
        return row;
    }

    static void styleChip(Activity a, TextView c, boolean on) {
        c.setBackground(on ? Theme.rounded(Theme.ACCENT, Theme.dpf(a, 20))
                : Theme.outlined(Theme.SURFACE2, Theme.STROKE, Theme.dpf(a, 20), Theme.dp(a, 1)));
        c.setTextColor(on ? Color.WHITE : Theme.TEXT2);
    }

    public static TextView note(Activity a, String s) {
        TextView t = Theme.text(a, s, 13, Theme.TEXT2, false);
        t.setLineSpacing(0, 1.2f);
        t.setPadding(0, Theme.dp(a, 4), 0, Theme.dp(a, 8));
        return t;
    }
}
