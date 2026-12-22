package com.mohammed.audiostudio;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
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
import com.mohammed.audiostudio.ui.WaveThumb;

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
    private LinearLayout list;
    // Picking several projects (long press) to delete them together.
    private final java.util.LinkedHashSet<String> picked = new java.util.LinkedHashSet<>();
    private boolean picking;
    private LinearLayout pickBar;
    private TextView pickCount, count;
    private final java.util.concurrent.ExecutorService thumbs = java.util.concurrent.Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new ProjectStore(getFilesDir());
        beats = new BeatStore(this);
        // Prepare the beats that ship with the app (first launch only takes a few seconds).
        new Thread(() -> {
            beats.ensureBuiltins(this, Progress.NONE);
            // nothing to refresh here: the beats live in their own screen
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
        root.setPadding(pad, Theme.dp(this, 22), pad, pad);
        scroll.addView(root);

        root.addView(Theme.text(this, "أوديو ستوديو", 26, Theme.TEXT, true));
        View gap0 = new View(this);
        root.addView(gap0, new LinearLayout.LayoutParams(1, Theme.dp(this, 18)));

        crashBanner(root);

        root.addView(newButton());
        LinearLayout pair = new LinearLayout(this);
        pair.setOrientation(LinearLayout.HORIZONTAL);
        View beat = tile(Icons.NOTE, "سجّل على إيقاع", () -> startActivity(new Intent(this, BeatsActivity.class)));
        View media = tile(Icons.FILM, "صوت أو فيديو", this::mediaSheet);
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, Theme.dp(this, 64), 1f), l2 = new LinearLayout.LayoutParams(0, Theme.dp(this, 64), 1f);
        l2.setMarginStart(Theme.dp(this, 10));
        pair.addView(beat, l1);
        pair.addView(media, l2);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = Theme.dp(this, 10);
        root.addView(pair, plp);

        LinearLayout sec = new LinearLayout(this);
        sec.setOrientation(LinearLayout.HORIZONTAL);
        sec.setPadding(Theme.dp(this, 2), Theme.dp(this, 28), Theme.dp(this, 2), Theme.dp(this, 12));
        sec.addView(Theme.text(this, "مشاريعك", 18, Theme.TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        count = Theme.text(this, "", 14, Theme.TEXT3, false);
        sec.addView(count);
        root.addView(sec);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list);
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        frame.addView(scroll);
        frame.addView(buildPickBar(), new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        setContentView(frame);
        if (b == null) handleShare(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleShare(intent);
    }

    /** Files shared to the app (share menu or "open with") become a new project right away. */
    private void handleShare(Intent in) {
        List<Uri> uris = MediaOpen.urisFromShare(in);
        if (uris.isEmpty()) return;
        setIntent(new Intent(this, MainActivity.class));
        MediaOpen.createProject(this, store, uris, this::open);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || (req != MediaOpen.REQ_GALLERY && req != MediaOpen.REQ_FILES)) return;
        MediaOpen.createProject(this, store, MediaOpen.urisFromResult(data), this::open);
    }

    private void mediaSheet() {
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.FILM, Theme.ACCENT2, "من الاستديو", "اختر فيديو، ونعدّل صوته ويرجع فيه", () -> MediaOpen.pickFromGallery(this)));
        items.add(new Dialogs.Item(Icons.IMPORT, Theme.ACCENT2, "من الملفات", "صوت أو فيديو، ملف أو أكثر", () -> MediaOpen.pickFromFiles(this)));
        Dialogs.sheet(this, "تعديل صوت أو فيديو", items);
    }

    /** A small card with an icon and a name. */
    private View tile(int icon, String label, Runnable click) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Theme.dp(this, 12), 0, Theme.dp(this, 8), 0);
        card.setPaddingRelative(Theme.dp(this, 14), 0, Theme.dp(this, 8), 0);
        card.setBackground(Theme.pressable(Theme.rounded(Theme.SURFACE, Theme.dpf(this, 22)), Theme.dpf(this, 22)));
        IconButton ic = new IconButton(this, icon, null).color(Theme.ACCENT2).scale(0.9f);
        ic.setClickable(false);
        ic.setFocusable(false);
        card.addView(ic, new LinearLayout.LayoutParams(Theme.dp(this, 24), Theme.dp(this, 24)));
        TextView t = Theme.text(this, label, 15, Theme.TEXT, true);
        t.setSingleLine(true);
        t.setPaddingRelative(Theme.dp(this, 10), 0, 0, 0);
        card.addView(t);
        card.setOnClickListener(v -> click.run());
        return card;
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }


    @Override
    protected void onDestroy() {
        super.onDestroy();
        beats.sources().shutdown();
        thumbs.shutdownNow();
    }

    /** The one big thing on this screen. */
    private View newButton() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(0, Theme.dp(this, 26), 0, Theme.dp(this, 20));
        card.setBackground(Theme.pressable(Theme.rounded(Theme.SURFACE, Theme.dpf(this, 30)), Theme.dpf(this, 30)));
        android.widget.FrameLayout ring = new android.widget.FrameLayout(this);
        ring.setBackground(Theme.rounded(Theme.alpha(Theme.ACCENT, 0.18f), Theme.dpf(this, 60)));
        IconButton mic = new IconButton(this, Icons.MIC, null).color(Color.WHITE).background(Theme.ACCENT).scale(0.42f);
        mic.setClickable(false);
        mic.setFocusable(false);
        ring.addView(mic, new android.widget.FrameLayout.LayoutParams(Theme.dp(this, 98), Theme.dp(this, 98), Gravity.CENTER));
        card.addView(ring, new LinearLayout.LayoutParams(Theme.dp(this, 118), Theme.dp(this, 118)));
        TextView t = Theme.text(this, "تسجيل جديد", 19, Theme.TEXT, true);
        t.setPadding(0, Theme.dp(this, 14), 0, 0);
        card.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setOnClickListener(v -> createProject());
        return card;
    }

    /** "اليوم 23:10", "أمس 09:00" or the day and month. */
    private static String when(long time) {
        java.util.Calendar a = java.util.Calendar.getInstance(), n = java.util.Calendar.getInstance();
        a.setTimeInMillis(time);
        String clock = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(time));
        boolean year = a.get(java.util.Calendar.YEAR) == n.get(java.util.Calendar.YEAR);
        if (year && a.get(java.util.Calendar.DAY_OF_YEAR) == n.get(java.util.Calendar.DAY_OF_YEAR)) return "اليوم " + clock;
        n.add(java.util.Calendar.DAY_OF_YEAR, -1);
        if (a.get(java.util.Calendar.YEAR) == n.get(java.util.Calendar.YEAR)
                && a.get(java.util.Calendar.DAY_OF_YEAR) == n.get(java.util.Calendar.DAY_OF_YEAR)) return "أمس " + clock;
        return new SimpleDateFormat(year ? "d MMMM" : "d MMMM yyyy", Locale.forLanguageTag("ar-u-nu-latn")).format(new Date(time));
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
        count.setText(projects.isEmpty() ? "" : String.valueOf(projects.size()));
        if (projects.isEmpty()) {
            TextView t = Theme.text(this, "أول تسجيل لك بيطلع هنا.", 14, Theme.TEXT3, false);
            t.setPadding(0, Theme.dp(this, 10), 0, 0);
            list.addView(t);
            return;
        }
        File shared = BeatStore.dir(this);
        for (Project p : projects) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            float rad = Theme.dpf(this, 22);
            card.setPaddingRelative(Theme.dp(this, 16), Theme.dp(this, 8), Theme.dp(this, 8), Theme.dp(this, 14));
            boolean on = picking && picked.contains(p.id);
            card.setBackground(Theme.pressable(on ? Theme.outlined(Theme.alpha(Theme.ACCENT, 0.16f), Theme.ACCENT, rad, Theme.dp(this, 2))
                    : Theme.rounded(Theme.SURFACE, rad), rad));
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = Theme.text(this, p.name, 16, Theme.TEXT, true);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            head.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            IconButton side = picking
                    ? new IconButton(this, on ? Icons.CHECK : Icons.PLUS, null).color(on ? Color.WHITE : Theme.TEXT3).background(on ? Theme.ACCENT : Theme.SURFACE2).scale(0.42f)
                    : new IconButton(this, Icons.MORE, null).color(Theme.TEXT2).scale(0.46f);
            if (picking) { side.setClickable(false); side.setFocusable(false); }
            else { side.setContentDescription("خيارات " + p.name); side.setOnClickListener(v -> projectMenu(p)); }
            head.addView(side, new LinearLayout.LayoutParams(Theme.dp(this, 42), Theme.dp(this, 42)));
            card.addView(head);
            WaveThumb wave = new WaveThumb(this);
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 34));
            wlp.setMarginEnd(Theme.dp(this, 8));
            wlp.topMargin = Theme.dp(this, 2);
            card.addView(wave, wlp);
            float[] ready = com.mohammed.audiostudio.audio.Thumbs.cached(p);
            if (ready != null) wave.set(ready);
            else thumbs.execute(() -> {
                float[] v = com.mohammed.audiostudio.audio.Thumbs.make(p, store.sourcesDir(p.id), shared, WaveThumb.BARS);
                runOnUiThread(() -> wave.set(v));
            });
            String meta = (p.isVideo() ? "فيديو  •  " : p.beatMode ? "على إيقاع  •  " : "")
                    + (p.duration() == 0 ? "فاضي" : Theme.duration(p.duration(), p.sampleRate)) + "  •  " + when(p.modified);
            TextView m = Theme.text(this, meta, 12.5f, Theme.TEXT2, false);
            m.setPadding(0, Theme.dp(this, 8), 0, 0);
            card.addView(m);
            card.setOnClickListener(v -> { if (picking) togglePick(p); else open(p.id); });
            card.setOnLongClickListener(v -> { togglePick(p); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Theme.dp(this, 10);
            list.addView(card, lp);
        }
    }

    private boolean isRecording(String id) {
        Session live = Session.current();
        return live != null && live.project.id.equals(id)
                && live.engine.state() == com.mohammed.audiostudio.audio.AudioEngine.State.RECORDING;
    }

    private void togglePick(Project p) {
        if (isRecording(p.id)) { Dialogs.toast(this, "هذا المشروع يسجّل الحين"); return; }
        if (!picked.remove(p.id)) picked.add(p.id);
        setPicking(!picked.isEmpty());
    }

    private void setPicking(boolean on) {
        if (!on) picked.clear();
        picking = on;
        pickBar.setVisibility(on ? View.VISIBLE : View.GONE);
        pickCount.setText("محدد " + picked.size());
        list.setPadding(0, 0, 0, on ? Theme.dp(this, 90) : 0);
        refresh();
    }

    private View buildPickBar() {
        pickBar = new LinearLayout(this);
        pickBar.setOrientation(LinearLayout.HORIZONTAL);
        pickBar.setGravity(Gravity.CENTER_VERTICAL);
        pickBar.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int p = Theme.dp(this, 12);
        pickBar.setPadding(p, p, p, p + Theme.dp(this, 8));
        pickBar.setBackground(Theme.rounded(Theme.SURFACE2, Theme.dpf(this, 22)));
        pickBar.setElevation(Theme.dpf(this, 8));
        IconButton close = new IconButton(this, Icons.CLOSE, null).color(Theme.TEXT).scale(0.45f);
        close.setOnClickListener(v -> setPicking(false));
        pickBar.addView(close, new LinearLayout.LayoutParams(Theme.dp(this, 44), Theme.dp(this, 44)));
        pickCount = Theme.text(this, "", 16, Theme.TEXT, true);
        pickCount.setPadding(Theme.dp(this, 6), 0, 0, 0);
        pickBar.addView(pickCount, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView all = Theme.text(this, "تحديد الكل", 14, Theme.ACCENT, true);
        int bp = Theme.dp(this, 10);
        all.setPadding(bp, bp, bp, bp);
        all.setOnClickListener(v -> {
            List<Project> ps = store.list();
            boolean everything = true;
            for (Project q : ps) if (!isRecording(q.id) && !picked.contains(q.id)) everything = false;
            picked.clear();
            if (!everything) for (Project q : ps) if (!isRecording(q.id)) picked.add(q.id);
            setPicking(!picked.isEmpty());
        });
        pickBar.addView(all);
        TextView del = Theme.text(this, "حذف", 15, Color.WHITE, true);
        del.setPadding(Theme.dp(this, 18), bp, Theme.dp(this, 18), bp);
        del.setBackground(Theme.rounded(Theme.RED, Theme.dpf(this, 14)));
        del.setOnClickListener(v -> {
            int n = picked.size();
            if (n == 0) return;
            Dialogs.confirm(this, n == 1 ? "حذف مشروع؟" : "حذف " + n + " مشاريع؟",
                    "بتنحذف نهائيًا مع كل الصوت اللي فيها.", "حذف", () -> {
                        for (String id : new ArrayList<>(picked)) if (!isRecording(id)) store.delete(id);
                        setPicking(false);
                    });
        });
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dl.leftMargin = Theme.dp(this, 6);
        pickBar.addView(del, dl);
        pickBar.setVisibility(View.GONE);
        LinearLayout wrap = new LinearLayout(this);
        int m = Theme.dp(this, 12);
        wrap.setPadding(m, 0, m, m);
        wrap.addView(pickBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (picking) { setPicking(false); return; }
        super.onBackPressed();
    }

    private void projectMenu(Project p) {
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.CHECK, Theme.ACCENT2, "تحديد", "عشان تحذف أكثر من مشروع", () -> togglePick(p)));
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
