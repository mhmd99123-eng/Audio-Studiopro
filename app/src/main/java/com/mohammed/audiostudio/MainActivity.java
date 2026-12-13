package com.mohammed.audiostudio;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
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
import com.mohammed.audiostudio.dsp.Progress;
import android.net.Uri;
import java.util.concurrent.atomic.AtomicBoolean;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.ui.Dialogs;
import com.mohammed.audiostudio.ui.IconButton;
import com.mohammed.audiostudio.ui.Icons;
import com.mohammed.audiostudio.ui.Theme;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Home: new recording and the list of projects. */
public final class MainActivity extends Activity {
    private ProjectStore store;
    private BeatStore beats;
    private LinearLayout beatList;
    private final PreviewPlayer preview = new PreviewPlayer();
    private String playingBeat;
    private static final int REQ_BEAT = 11;
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new ProjectStore(getFilesDir());
        beats = new BeatStore(this);
        // Prepare the beats that ship with the app (first launch only takes a few seconds).
        new Thread(() -> {
            beats.ensureBuiltins(this, Progress.NONE);
            runOnUiThread(this::refreshBeats);
        }, "builtin-beats").start();
        getWindow().setStatusBarColor(Theme.BG);
        getWindow().setNavigationBarColor(Theme.BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Theme.BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int pad = Theme.dp(this, 20);
        root.setPadding(pad, Theme.dp(this, 28), pad, pad);
        scroll.addView(root);

        root.addView(Theme.text(this, "أوديو ستوديو", 28, Theme.TEXT, true));
        TextView sub = Theme.text(this, "سجّل، عدّل، نظّف الصوت، وغيّر هويته", 14, Theme.TEXT2, false);
        sub.setPadding(0, Theme.dp(this, 2), 0, Theme.dp(this, 20));
        root.addView(sub);

        crashBanner(root);

        root.addView(newButton());
        View gap = new View(this);
        root.addView(gap, new LinearLayout.LayoutParams(1, Theme.dp(this, 10)));
        root.addView(beatButton());

        LinearLayout beatHead = new LinearLayout(this);
        beatHead.setOrientation(LinearLayout.HORIZONTAL);
        beatHead.setGravity(Gravity.CENTER_VERTICAL);
        beatHead.setPadding(0, Theme.dp(this, 26), 0, Theme.dp(this, 10));
        beatHead.addView(Theme.text(this, "الإيقاعات", 16, Theme.TEXT2, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView addBeat = Theme.text(this, "+ إضافة إيقاع", 14, Theme.ACCENT2, true);
        addBeat.setOnClickListener(v -> pickBeat());
        beatHead.addView(addBeat);
        root.addView(beatHead);
        beatList = new LinearLayout(this);
        beatList.setOrientation(LinearLayout.VERTICAL);
        root.addView(beatList);

        TextView sec = Theme.text(this, "مشاريعك", 16, Theme.TEXT2, true);
        sec.setPadding(0, Theme.dp(this, 26), 0, Theme.dp(this, 10));
        root.addView(sec);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        refreshBeats();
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
    }

    private View beatButton() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int p = Theme.dp(this, 16);
        card.setPadding(p, p, p, p);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TR_BL, new int[]{0xFF1FB6D0, 0xFF0E7490});
        g.setCornerRadius(Theme.dpf(this, 22));
        card.setBackground(g);
        IconButton ic = new IconButton(this, Icons.VOICE, null).color(Color.WHITE).background(0x33FFFFFF).scale(0.5f);
        ic.setClickable(false);
        card.addView(ic, new LinearLayout.LayoutParams(Theme.dp(this, 52), Theme.dp(this, 52)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Theme.dp(this, 14), 0, 0, 0);
        texts.addView(Theme.text(this, "تسجيل على إيقاع", 19, Color.WHITE, true));
        texts.addView(Theme.text(this, "الإيقاع بمسار وصوتك بمسار، وتسمعه بالسماعة", 13, 0xCCFFFFFF, false));
        card.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.setOnClickListener(v -> {
            List<BeatStore.Beat> list = beats.list(this);
            if (list.isEmpty()) { pickBeat(); return; }
            List<Dialogs.Item> items = new ArrayList<>();
            for (BeatStore.Beat b : list)
                items.add(new Dialogs.Item(Icons.VOICE, Theme.ACCENT2, b.name, beatMeta(b), () -> startOnBeat(b)));
            items.add(new Dialogs.Item(Icons.PLUS, Theme.TEXT2, "إضافة إيقاع جديد", "من ملفات الجوال", this::pickBeat));
            Dialogs.sheet(this, "اختر الإيقاع", items);
        });
        return card;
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
            texts.setPadding(Theme.dp(this, 10), 0, 0, 0);
            texts.addView(Theme.text(this, b.name, 15, Theme.TEXT, true));
            texts.addView(Theme.text(this, beatMeta(b), 12, Theme.TEXT2, false));
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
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

    private static String beatMeta(BeatStore.Beat b) {
        if (b.pending) return "يتجهّز…";
        String s = (b.bpm > 0 ? Math.round(b.bpm) + " BPM  •  " : "") + "يتكرر  •  " + Theme.duration(b.length, Project.SAMPLE_RATE);
        return b.builtin ? s + "  •  مدمج" : s;
    }

    private void togglePreview(BeatStore.Beat b) {
        if (b.pending) { Dialogs.toast(this, "الإيقاع يتجهّز، ثواني"); return; }
        if (b.id.equals(playingBeat)) {
            preview.stop();
            playingBeat = null;
            refreshBeats();
            return;
        }
        int n = (int) Math.min(b.length, 30L * Project.SAMPLE_RATE);
        float[] buf = new float[n];
        beats.sources().read(b.id, 0, buf, 0, n);
        preview.play(buf);
        playingBeat = b.id;
        refreshBeats();
    }

    private void beatMenu(BeatStore.Beat b) {
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.TRACK, Theme.ACCENT2, "إعادة تسمية", null, () ->
                Dialogs.input(this, "اسم الإيقاع", b.name, n -> {
                    try { beats.rename(b, n); } catch (Exception ignored) { }
                    refreshBeats();
                })));
        if (!b.builtin) items.add(new Dialogs.Item(Icons.DELETE, Theme.RED, "حذف من المكتبة", null, () -> {
            if (BeatStore.usedBy(store, b.id)) {
                Dialogs.message(this, "مستخدم", "فيه مشاريع تستخدم هذا الإيقاع. احذف المشاريع أول أو خلّه.");
                return;
            }
            beats.delete(b);
            refreshBeats();
        }));
        Dialogs.sheet(this, b.name, items);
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

    private View newButton() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int p = Theme.dp(this, 18);
        card.setPadding(p, p, p, p);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TR_BL, new int[]{0xFF8B6CFF, 0xFF5B3DF0});
        g.setCornerRadius(Theme.dpf(this, 22));
        card.setBackground(g);
        IconButton mic = new IconButton(this, Icons.MIC, null).color(Color.WHITE).background(0x33FFFFFF).scale(0.5f);
        mic.setClickable(false);
        card.addView(mic, new LinearLayout.LayoutParams(Theme.dp(this, 56), Theme.dp(this, 56)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Theme.dp(this, 14), 0, 0, 0);
        texts.addView(Theme.text(this, "تسجيل جديد", 20, Color.WHITE, true));
        texts.addView(Theme.text(this, "مشروع جديد يبدأ بمسار للمايك", 13, 0xCCFFFFFF, false));
        card.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.setOnClickListener(v -> createProject());
        return card;
    }

    private void createProject() {
        String name = "تسجيل " + new SimpleDateFormat("d/M HH:mm", Locale.US).format(new Date());
        Project p = Project.create(name);
        try {
            store.save(p);
        } catch (Exception e) {
            Dialogs.message(this, "خطأ", "تعذّر إنشاء المشروع: " + e.getMessage());
            return;
        }
        open(p.id);
    }

    private void open(String id) {
        startActivity(new Intent(this, EditorActivity.class).putExtra("id", id));
    }

    private void refresh() {
        list.removeAllViews();
        Session live = Session.current();
        if (live != null && live.engine.state() == com.mohammed.audiostudio.audio.AudioEngine.State.RECORDING) {
            LinearLayout rec = new LinearLayout(this);
            rec.setOrientation(LinearLayout.HORIZONTAL);
            rec.setGravity(Gravity.CENTER_VERTICAL);
            int pd = Theme.dp(this, 14);
            rec.setPadding(pd, pd, pd, pd);
            rec.setBackground(Theme.outlined(Theme.alpha(Theme.RED, 0.12f), Theme.RED, Theme.dpf(this, 18), Theme.dp(this, 1)));
            IconButton dot = new IconButton(this, Icons.RECORD, null).color(Theme.RED).scale(0.5f);
            dot.setClickable(false);
            rec.addView(dot, new LinearLayout.LayoutParams(Theme.dp(this, 36), Theme.dp(this, 36)));
            TextView tv = Theme.text(this, "يسجّل الحين في «" + live.project.name + "» — اضغط للرجوع", 15, Theme.TEXT, true);
            tv.setPadding(Theme.dp(this, 8), 0, 0, 0);
            rec.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            rec.setOnClickListener(v -> open(live.project.id));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Theme.dp(this, 12);
            list.addView(rec, lp);
        }
        List<Project> projects = store.list();
        if (projects.isEmpty()) {
            TextView t = Theme.text(this, "ما عندك مشاريع للحين. اضغط «تسجيل جديد» وابدأ.", 14, Theme.TEXT3, false);
            t.setPadding(0, Theme.dp(this, 10), 0, 0);
            list.addView(t);
            return;
        }
        SimpleDateFormat df = new SimpleDateFormat("d MMM، HH:mm", new Locale("ar"));
        for (Project p : projects) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            int pad = Theme.dp(this, 14);
            card.setPadding(pad, pad, pad, pad);
            card.setBackground(Theme.rounded(Theme.SURFACE, Theme.dpf(this, 18)));
            IconButton ic = new IconButton(this, Icons.VOICE, null).color(Theme.ACCENT2).background(Theme.alpha(Theme.ACCENT2, 0.14f)).scale(0.5f);
            ic.setClickable(false);
            card.addView(ic, new LinearLayout.LayoutParams(Theme.dp(this, 46), Theme.dp(this, 46)));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(Theme.dp(this, 12), 0, 0, 0);
            texts.addView(Theme.text(this, p.name, 16, Theme.TEXT, true));
            String meta = Theme.duration(p.duration(), p.sampleRate) + "  •  " + p.tracks.size() + " مسار  •  " + df.format(new Date(p.modified));
            texts.addView(Theme.text(this, meta, 12.5f, Theme.TEXT2, false));
            card.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            IconButton more = new IconButton(this, Icons.MORE, null).color(Theme.TEXT2).scale(0.45f);
            more.setOnClickListener(v -> projectMenu(p));
            card.addView(more, new LinearLayout.LayoutParams(Theme.dp(this, 40), Theme.dp(this, 40)));
            card.setOnClickListener(v -> open(p.id));
            card.setOnLongClickListener(v -> { projectMenu(p); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Theme.dp(this, 10);
            list.addView(card, lp);
        }
    }

    private void projectMenu(Project p) {
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.TRACK, Theme.ACCENT2, "إعادة تسمية", null, () ->
                Dialogs.input(this, "اسم المشروع", p.name, name -> {
                    p.name = name;
                    try { store.save(p); } catch (Exception ignored) { }
                    refresh();
                })));
        items.add(new Dialogs.Item(Icons.DUPLICATE, Theme.ACCENT, "نسخة من المشروع", "نسخة كاملة بكل الصوت", () -> {
            try {
                store.duplicate(p.id, p.name + " (نسخة)");
            } catch (Exception e) {
                Dialogs.message(this, "خطأ", "تعذّر النسخ: " + e.getMessage());
            }
            refresh();
        }));
        items.add(new Dialogs.Item(Icons.DELETE, Theme.RED, "حذف", "يحذف المشروع وكل تسجيلاته", () ->
                Dialogs.confirm(this, "حذف المشروع؟", "«" + p.name + "» بيتحذف نهائيًا مع كل الصوت اللي فيه.", "حذف", () -> {
                    store.delete(p.id);
                    refresh();
                })));
        Dialogs.sheet(this, p.name, items);
    }

    private void crashBanner(LinearLayout root) {
        File f = App.crashFile(this);
        if (!f.exists()) return;
        String report;
        try {
            report = new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return;
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = Theme.dp(this, 14);
        card.setPadding(p, p, p, p);
        card.setBackground(Theme.outlined(Theme.alpha(Theme.RED, 0.10f), Theme.alpha(Theme.RED, 0.5f), Theme.dpf(this, 16), Theme.dp(this, 1)));
        card.addView(Theme.text(this, "التطبيق قفل في المرة اللي فاتت", 15, Theme.TEXT, true));
        card.addView(Dialogs.note(this, "انسخ التقرير وأرسله عشان نصلّح الخطأ."));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(Dialogs.button(this, "نسخ التقرير", true, () -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("crash", report));
            Dialogs.toast(this, "تم النسخ");
        }));
        View gap = new View(this);
        row.addView(gap, new LinearLayout.LayoutParams(Theme.dp(this, 10), 1));
        row.addView(Dialogs.button(this, "إخفاء", false, () -> {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            root.removeView(card);
        }));
        card.addView(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Theme.dp(this, 16);
        root.addView(card, lp);
    }
}
