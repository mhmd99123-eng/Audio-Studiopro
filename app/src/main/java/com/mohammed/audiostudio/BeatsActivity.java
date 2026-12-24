package com.mohammed.audiostudio;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.mohammed.audiostudio.audio.BeatStore;
import com.mohammed.audiostudio.audio.PreviewPlayer;
import com.mohammed.audiostudio.audio.ProjectStore;
import com.mohammed.audiostudio.dsp.ArabicRhythms;
import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.ui.Dialogs;
import com.mohammed.audiostudio.ui.IconButton;
import com.mohammed.audiostudio.ui.Icons;
import com.mohammed.audiostudio.ui.Theme;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** The beat library: listen, add, rename and start a project on a beat. */
public final class BeatsActivity extends Activity {
    private static final int REQ_BEAT = 11;
    private ProjectStore store;
    private BeatStore beats;
    private LinearLayout beatList;
    private final PreviewPlayer preview = new PreviewPlayer();
    private String playingBeat;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new ProjectStore(getFilesDir());
        beats = new BeatStore(this);
        getWindow().setStatusBarColor(Theme.BG);
        getWindow().setNavigationBarColor(Theme.BG);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Theme.BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int pad = Theme.dp(this, 20);
        root.setPadding(pad, Theme.dp(this, 16), pad, pad);
        scroll.addView(root);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        IconButton back = new IconButton(this, Icons.BACK, null).scale(0.42f);
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(Theme.dp(this, 44), Theme.dp(this, 44)));
        TextView title = Theme.text(this, "الإيقاعات", 26, Theme.TEXT, true);
        title.setPadding(0, 0, Theme.dp(this, 6), 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top);
        TextView sub = Theme.text(this, "اسمع الإيقاع، واضغط «سجّل عليه»: الإيقاع يتكرر بمسار وأنت تسجّل بمسار.", 13.5f, Theme.TEXT2, false);
        sub.setPadding(0, Theme.dp(this, 4), 0, Theme.dp(this, 16));
        root.addView(sub);

        TextView add = Dialogs.button(this, "+ إضافة إيقاع من ملفاتك", false, this::pickBeat);
        root.addView(add, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View gap0 = new View(this);
        root.addView(gap0, new LinearLayout.LayoutParams(1, Theme.dp(this, 8)));
        TextView arabic = Dialogs.button(this, "🥁 إيقاعات عربية جاهزة (" + ArabicRhythms.ALL.size() + ")", true, this::arabicPanel);
        root.addView(arabic, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View gap = new View(this);
        root.addView(gap, new LinearLayout.LayoutParams(1, Theme.dp(this, 14)));

        beatList = new LinearLayout(this);
        beatList.setOrientation(LinearLayout.VERTICAL);
        root.addView(beatList);
        setContentView(scroll);
        refreshBeats();
        new Thread(() -> {
            beats.ensureBuiltins(this, Progress.NONE);
            runOnUiThread(this::refreshBeats);
        }, "builtin-beats").start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        preview.stop();
        playingBeat = null;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        beats.sources().shutdown();
        maker.shutdownNow();
    }

    private void open(String id) {
        startActivity(new Intent(this, EditorActivity.class).putExtra("id", id));
    }

    private void pickBeat() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(i, REQ_BEAT); } catch (RuntimeException e) { Dialogs.toast(this, "ما لقيت تطبيق لاختيار الملفات"); }
    }


    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_BEAT || res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) for (int k = 0; k < data.getClipData().getItemCount(); k++) uris.add(data.getClipData().getItemAt(k).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return;
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(this, "أضيف الإيقاعات…", () -> cancelled.set(true));
        new Thread(() -> {
            String err = null;
            for (int k = 0; k < uris.size(); k++) {
                final int kk = k;
                try {
                    beats.add(this, uris.get(k), f -> { card.update((kk + f) / uris.size()); return !cancelled.get(); });
                } catch (Progress.Cancelled e) {
                    break;
                } catch (Throwable e) {
                    err = e.getMessage();
                }
            }
            final String fe = err;
            runOnUiThread(() -> {
                card.dismiss();
                refreshBeats();
                if (fe != null) Dialogs.message(this, "ما قدرت أضيف كل الملفات", fe);
            });
        }, "beats").start();
    }


    private void refreshBeats() {
        beatList.removeAllViews();
        List<BeatStore.Beat> list = beats.list(this);
        if (list.isEmpty()) {
            TextView t = Theme.text(this, "أضف إيقاعاتك (MP3 أو WAV أو حتى فيديو) وسجّل عليها.", 13.5f, Theme.TEXT3, false);
            beatList.addView(t);
            return;
        }
        for (BeatStore.Beat b : list) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int pd = Theme.dp(this, 10);
            row.setPadding(pd, pd, pd, pd);
            row.setBackground(Theme.rounded(Theme.SURFACE, Theme.dpf(this, 16)));
            boolean playing = b.id.equals(playingBeat);
            IconButton play = new IconButton(this, playing ? Icons.STOP : Icons.PLAY, null).color(Theme.ACCENT2)
                    .background(Theme.alpha(Theme.ACCENT2, 0.15f)).scale(0.42f);
            play.setOnClickListener(v -> togglePreview(b));
            row.addView(play, new LinearLayout.LayoutParams(Theme.dp(this, 42), Theme.dp(this, 42)));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(0, 0, Theme.dp(this, 10), 0);
            texts.addView(Theme.text(this, b.name, 15, Theme.TEXT, true));
            texts.addView(Theme.text(this, beatMeta(b), 12, Theme.TEXT2, false));
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (!b.builtin) {
                IconButton del = new IconButton(this, Icons.DELETE, null).color(Theme.RED).scale(0.42f);
                del.setContentDescription("حذف");
                del.setOnClickListener(v -> confirmDelete(b));
                row.addView(del, new LinearLayout.LayoutParams(Theme.dp(this, 40), Theme.dp(this, 40)));
            }
            TextView rec = Dialogs.button(this, "سجّل عليه", true, () -> startOnBeat(b));
            row.addView(rec);
            row.setOnLongClickListener(v -> { beatMenu(b); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Theme.dp(this, 8);
            beatList.addView(row, lp);
        }
        TextView tip = Theme.text(this, "اضغط مطوّلًا على الإيقاع لإعادة التسمية أو الحذف.", 12, Theme.TEXT3, false);
        beatList.addView(tip);
    }


    static String beatMeta(BeatStore.Beat b) {
        if (b.pending) return "يتجهّز…";
        final String rlm = "\u200F";
        StringBuilder s = new StringBuilder();
        if (b.bpm > 0) s.append(rlm).append(Math.round(b.bpm)).append(" BPM").append(rlm).append("  ·  ");
        s.append("المدة ").append(rlm).append(Theme.time(b.length, Project.SAMPLE_RATE, false)).append(rlm);
        if (b.builtin) s.append("  ·  مدمج");
        return s.toString();
    }


    private void togglePreview(BeatStore.Beat b) {
        if (b.pending) { Dialogs.toast(this, "الإيقاع يتجهّز، ثواني"); return; }
        if (b.id.equals(playingBeat)) {
            preview.stop();
            playingBeat = null;
            refreshBeats();
            return;
        }
        preview.playLoop(beats.sources(), b.id, b.length);
        playingBeat = b.id;
        refreshBeats();
    }


    private void confirmDelete(BeatStore.Beat b) {
        boolean used = BeatStore.usedBy(store, b.id);
        String msg = "«" + b.name + "» بينحذف من مكتبة الإيقاعات."
                + (used ? "\n\nفيه مشاريع تستخدمه، وبيبقى محفوظ داخلها فما تخرب." : "");
        Dialogs.confirm(this, "حذف الإيقاع؟", msg, "حذف", () -> {
            preview.stop();
            playingBeat = null;
            try {
                beats.deleteKeepingProjects(store, b);
            } catch (Exception e) {
                Dialogs.message(this, "خطأ", "ما قدرت أحذفه: " + e.getMessage());
            }
            refreshBeats();
            Dialogs.toast(this, "انحذف ✓");
        });
    }

    private void beatMenu(BeatStore.Beat b) {
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.TRACK, Theme.ACCENT2, "إعادة تسمية", null, () ->
                Dialogs.input(this, "اسم الإيقاع", b.name, n -> {
                    try { beats.rename(b, n); } catch (Exception ignored) { }
                    refreshBeats();
                })));
        if (!b.builtin) items.add(new Dialogs.Item(Icons.DELETE, Theme.RED, "حذف من المكتبة", null, () -> confirmDelete(b)));
        Dialogs.sheet(this, b.name, items);
    }


    // ------------------------------------------------------------------ Arabic rhythms made in code

    private String previewing;
    private final java.util.concurrent.ExecutorService maker = java.util.concurrent.Executors.newSingleThreadExecutor();

    /** The list of ready Arabic rhythms. */
    private void arabicPanel() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Dialogs.note(this, "طبلة ورق مصنوعة داخل التطبيق، فما تاخذ مساحة. اضغط ▶ تسمع، أو «اختر» تضبط السرعة وتسجّل عليه."));
        for (ArabicRhythms.Rhythm r : ArabicRhythms.ALL) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int pd = Theme.dp(this, 8);
            row.setPadding(pd, pd, pd, pd);
            row.setBackground(Theme.rounded(Theme.SURFACE2, Theme.dpf(this, 14)));
            IconButton play = new IconButton(this, Icons.PLAY, null).color(Theme.ACCENT2)
                    .background(Theme.alpha(Theme.ACCENT2, 0.15f)).scale(0.42f);
            play.setOnClickListener(v -> previewRhythm(r, r.bpm, true, r.claps, play));
            row.addView(play, new LinearLayout.LayoutParams(Theme.dp(this, 40), Theme.dp(this, 40)));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(Theme.dp(this, 8), 0, Theme.dp(this, 8), 0);
            texts.addView(Theme.text(this, r.name, 15, Theme.TEXT, true));
            texts.addView(Theme.text(this, "\u200F" + r.meter + "  ·  " + r.about, 12, Theme.TEXT2, false));
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(Dialogs.button(this, "اختر", false, () -> rhythmPanel(r)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Theme.dp(this, 6);
            box.addView(row, lp);
        }
        Dialogs.panel(this, "إيقاعات عربية", box, "إغلاق", null, null, null)
                .setOnDismissListener(d -> stopPreview());
    }

    /** Tempo, riq and claps, then record on it. */
    private void rhythmPanel(ArabicRhythms.Rhythm r) {
        stopPreview();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Dialogs.note(this, "\u200F" + r.meter + "  ·  " + r.about));
        Dialogs.Slider bpm = new Dialogs.Slider(this, "السرعة", 40, 240, 200, r.bpm, v -> Math.round(v) + " BPM");
        box.addView(bpm.view);
        android.widget.Switch riq = sw("رق (دف بصنوج)", true);
        box.addView(riq);
        android.widget.Switch claps = sw("تصفيق", r.claps);
        box.addView(claps);
        IconButton play = new IconButton(this, Icons.PLAY, "اسمع").color(Theme.ACCENT2).scale(0.42f);
        play.setOnClickListener(v -> previewRhythm(r, Math.round(bpm.get()), riq.isChecked(), claps.isChecked(), play));
        box.addView(play, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 60)));
        box.addView(Dialogs.note(this, "بعد ما يفتح المشروع تقدر تغيّر السرعة والنغمة من زر «الإيقاع»."));
        Dialogs.panel(this, r.name, box, "سجّل عليه", () -> startOnRhythm(r, Math.round(bpm.get()), riq.isChecked(), claps.isChecked()),
                "إغلاق", null).setOnDismissListener(d -> stopPreview());
    }

    private android.widget.Switch sw(String label, boolean on) {
        android.widget.Switch s = new android.widget.Switch(this);
        s.setText(label);
        s.setTextColor(Theme.TEXT);
        s.setTextSize(14);
        s.setChecked(on);
        s.setPadding(0, Theme.dp(this, 8), 0, Theme.dp(this, 8));
        int[][] states = {{android.R.attr.state_checked}, {}};
        s.setThumbTintList(new android.content.res.ColorStateList(states, new int[]{Theme.ACCENT, Theme.TEXT2}));
        s.setTrackTintList(new android.content.res.ColorStateList(states, new int[]{Theme.alpha(Theme.ACCENT, 0.5f), Theme.STROKE}));
        return s;
    }

    private IconButton previewButton;

    private void previewRhythm(ArabicRhythms.Rhythm r, float bpm, boolean riq, boolean claps, IconButton btn) {
        String key = r.id + bpm + riq + claps;
        if (key.equals(previewing)) { stopPreview(); return; }
        stopPreview();
        previewing = key;
        previewButton = btn;
        btn.icon(Icons.STOP);
        maker.execute(() -> {
            float[] x = ArabicRhythms.render(r, bpm, riq, claps, Project.SAMPLE_RATE);
            // Twice round, so you hear it loop.
            float[] two = new float[x.length * 2];
            System.arraycopy(x, 0, two, 0, x.length);
            System.arraycopy(x, 0, two, x.length, x.length);
            runOnUiThread(() -> { if (key.equals(previewing)) preview.play(two); });
        });
    }

    private void stopPreview() {
        preview.stop();
        previewing = null;
        if (previewButton != null) previewButton.icon(Icons.PLAY);
        previewButton = null;
    }

    private void startOnRhythm(ArabicRhythms.Rhythm r, float bpm, boolean riq, boolean claps) {
        stopPreview();
        Dialogs.ProgressCard card = Dialogs.progress(this, "أجهّز الإيقاع…", null);
        String name = r.name + " · " + Math.round(bpm) + (riq ? " · رق" : "") + (claps ? " · تصفيق" : "");
        maker.execute(() -> {
            String err = null;
            Project p = null;
            try {
                float[] x = ArabicRhythms.render(r, bpm, riq, claps, Project.SAMPLE_RATE);
                BeatStore.Beat b = beats.addGenerated(name, x, bpm);
                p = beats.newProject(store, b);
            } catch (Throwable e) {
                err = e.getMessage();
            }
            final String fe = err;
            final Project fp = p;
            runOnUiThread(() -> {
                card.dismiss();
                refreshBeats();
                if (fe != null || fp == null) Dialogs.message(this, "خطأ", "ما قدرت أجهّز الإيقاع: " + fe);
                else open(fp.id);
            });
        });
    }

    private void startOnBeat(BeatStore.Beat b) {
        if (b.pending) { Dialogs.toast(this, "الإيقاع يتجهّز، ثواني"); return; }
        preview.stop();
        playingBeat = null;
        try {
            Project p = beats.newProject(store, b);
            open(p.id);
        } catch (Exception e) {
            Dialogs.message(this, "خطأ", "ما قدرت أفتح المشروع: " + e.getMessage());
        }
    }

}
