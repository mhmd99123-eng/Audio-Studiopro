package com.mohammed.audiostudio;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import com.mohammed.audiostudio.audio.AudioEngine;
import com.mohammed.audiostudio.audio.Exporter;
import com.mohammed.audiostudio.audio.FxRunner;
import com.mohammed.audiostudio.audio.Importer;
import com.mohammed.audiostudio.audio.PreviewPlayer;
import com.mohammed.audiostudio.audio.ProjectStore;
import com.mohammed.audiostudio.audio.Sources;
import com.mohammed.audiostudio.dsp.BlockFx;
import com.mohammed.audiostudio.dsp.DeepFilter;
import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.dsp.NoiseGate;
import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.dsp.VoiceIdentity;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Edits;
import com.mohammed.audiostudio.model.History;
import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;
import com.mohammed.audiostudio.ui.Dialogs;
import com.mohammed.audiostudio.ui.IconButton;
import com.mohammed.audiostudio.ui.Icons;
import com.mohammed.audiostudio.ui.LevelMeter;
import com.mohammed.audiostudio.ui.Prefs;
import com.mohammed.audiostudio.ui.Theme;
import com.mohammed.audiostudio.ui.TimelineView;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** The editor: record, play, edit and process a project. */
public final class EditorActivity extends Activity implements TimelineView.Host, AudioEngine.Listener {
    private static final int REQ_MIC = 1, REQ_IMPORT = 2;
    private static final int SR = Project.SAMPLE_RATE;

    private ProjectStore store;
    private Project project;
    private final History history = new History();
    private Sources sources;
    private AudioEngine engine;
    private Prefs prefs;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final PreviewPlayer preview = new PreviewPlayer();
    private static byte[] denoiseModel;

    private TimelineView timeline;
    private TextView title, timeText, hint;
    private LevelMeter meter;
    private IconButton playBtn, recBtn, undoBtn, redoBtn;
    private IconButton splitBtn, deleteBtn, rippleBtn, dupBtn, fadeBtn, gainBtn;
    private boolean pendingRecord;
    private boolean ticking;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new ProjectStore(getFilesDir());
        prefs = new Prefs(this);
        String id = getIntent().getStringExtra("id");
        try {
            project = id == null ? null : store.load(id);
        } catch (Exception e) {
            project = null;
        }
        if (project == null) { finish(); return; }
        sources = new Sources(store.sourcesDir(project.id));
        engine = new AudioEngine(sources);
        engine.setListener(this);
        engine.setOrphanHandler(this::commitTake);
        engine.projectChanged(project);
        getWindow().setStatusBarColor(Theme.SURFACE);
        getWindow().setNavigationBarColor(Theme.SURFACE);
        setContentView(buildUi());
        timeline.post(() -> { timeline.zoomToFit(); updateUi(); });
    }

    @Override
    protected void onPause() {
        super.onPause();
        preview.stop();
        if (engine != null && engine.state() == AudioEngine.State.PLAYING) engine.stop();
        save();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (engine == null) return;
        if (engine.state() == AudioEngine.State.RECORDING) commitTake(engine.stop());
        engine.release();
        RecordService.stop(this);
        save();
        final Sources s = sources;
        final java.util.Set<String> keep = project.usedSources();
        worker.execute(() -> { s.deleteUnused(keep); s.shutdown(); });
        worker.shutdown();
    }

    @Override
    public void onBackPressed() {
        if (engine.state() == AudioEngine.State.RECORDING) {
            Dialogs.confirm(this, "توقف التسجيل؟", "التسجيل شغّال. نوقفه ونحفظه ونطلع؟", "إيقاف وخروج", () -> {
                commitTake(engine.stop());
                finish();
            });
            return;
        }
        super.onBackPressed();
    }

    private void save() {
        if (project == null) return;
        try { store.save(project); } catch (IOException ignored) { }
    }

    // ------------------------------------------------------------------ UI

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        // Top bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(Theme.SURFACE);
        int tp = Theme.dp(this, 6);
        top.setPadding(tp, tp, tp, tp);
        IconButton back = new IconButton(this, Icons.BACK, null).scale(0.42f);
        back.setOnClickListener(v -> onBackPressed());
        top.addView(back, sq(44));
        title = Theme.text(this, project.name, 17, Theme.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(Theme.dp(this, 6), 0, Theme.dp(this, 6), 0);
        title.setOnClickListener(v -> Dialogs.input(this, "اسم المشروع", project.name, n -> {
            project.name = n;
            title.setText(n);
            save();
        }));
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        undoBtn = new IconButton(this, Icons.UNDO, null).scale(0.45f);
        undoBtn.setOnClickListener(v -> undo());
        top.addView(undoBtn, sq(44));
        redoBtn = new IconButton(this, Icons.REDO, null).scale(0.45f);
        redoBtn.setOnClickListener(v -> redo());
        top.addView(redoBtn, sq(44));
        IconButton export = new IconButton(this, Icons.EXPORT, null).scale(0.45f).color(Theme.ACCENT2);
        export.setOnClickListener(v -> exportDialog());
        top.addView(export, sq(44));
        root.addView(top);

        // Time and hint
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(Gravity.CENTER_HORIZONTAL);
        info.setPadding(0, Theme.dp(this, 10), 0, Theme.dp(this, 8));
        timeText = Theme.text(this, "00:00.0", 34, Theme.TEXT, true);
        timeText.setGravity(Gravity.CENTER);
        timeText.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        timeText.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        info.addView(timeText);
        FrameLayout hintBox = new FrameLayout(this);
        hint = Theme.text(this, "", 13, Theme.TEXT2, false);
        hint.setGravity(Gravity.CENTER);
        hintBox.addView(hint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 20)));
        meter = new LevelMeter(this);
        meter.setVisibility(View.GONE);
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(Theme.dp(this, 220), Theme.dp(this, 8));
        mlp.gravity = Gravity.CENTER;
        hintBox.addView(meter, mlp);
        info.addView(hintBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 22)));
        root.addView(info);

        // Timeline
        timeline = new TimelineView(this, this);
        root.addView(timeline, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Edit bar
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setBackgroundColor(Theme.SURFACE);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(Theme.dp(this, 4), Theme.dp(this, 6), Theme.dp(this, 4), Theme.dp(this, 2));
        bar.addView(tool(Icons.WAND, "أدوات", Theme.ACCENT, this::toolsSheet));
        splitBtn = tool(Icons.SPLIT, "قص", Theme.TEXT, this::split);
        bar.addView(splitBtn);
        deleteBtn = tool(Icons.DELETE, "حذف", Theme.TEXT, this::delete);
        bar.addView(deleteBtn);
        rippleBtn = tool(Icons.RIPPLE, "حذف وسحب", Theme.TEXT, this::rippleDelete);
        bar.addView(rippleBtn);
        dupBtn = tool(Icons.DUPLICATE, "تكرار", Theme.TEXT, this::duplicate);
        bar.addView(dupBtn);
        fadeBtn = tool(Icons.FADE, "تلاشي", Theme.TEXT, this::fadeDialog);
        bar.addView(fadeBtn);
        gainBtn = tool(Icons.VOLUME, "مستوى", Theme.TEXT, this::gainDialog);
        bar.addView(gainBtn);
        bar.addView(tool(Icons.IMPORT, "استيراد", Theme.TEXT, this::pickImport));
        hs.addView(bar);
        root.addView(hs);

        // Transport
        LinearLayout tr = new LinearLayout(this);
        tr.setOrientation(LinearLayout.HORIZONTAL);
        tr.setGravity(Gravity.CENTER);
        tr.setBackgroundColor(Theme.SURFACE);
        tr.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        tr.setPadding(0, Theme.dp(this, 4), 0, Theme.dp(this, 14));
        IconButton toStart = new IconButton(this, Icons.TO_START, "البداية").scale(0.42f);
        toStart.setOnClickListener(v -> onSeek(0));
        tr.addView(toStart, transportLp(64));
        IconButton rew = new IconButton(this, Icons.REWIND, "5 ث").scale(0.42f);
        rew.setOnClickListener(v -> onSeek(Math.max(0, engine.position() - 5L * SR)));
        tr.addView(rew, transportLp(64));
        recBtn = new IconButton(this, Icons.RECORD, null).color(0xFFFFFFFF).background(Theme.RED).scale(0.62f);
        recBtn.setContentDescription("تسجيل");
        recBtn.setOnClickListener(v -> toggleRecord());
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(Theme.dp(this, 76), Theme.dp(this, 76));
        rlp.setMargins(Theme.dp(this, 10), 0, Theme.dp(this, 10), 0);
        tr.addView(recBtn, rlp);
        playBtn = new IconButton(this, Icons.PLAY, null).background(Theme.SURFACE2).scale(0.5f);
        playBtn.setContentDescription("تشغيل");
        playBtn.setOnClickListener(v -> togglePlay());
        tr.addView(playBtn, transportLp(60));
        IconButton fwd = new IconButton(this, Icons.FORWARD, "5 ث").scale(0.42f);
        fwd.setOnClickListener(v -> onSeek(engine.position() + 5L * SR));
        tr.addView(fwd, transportLp(64));
        root.addView(tr);
        return root;
    }

    private LinearLayout.LayoutParams sq(int dp) { return new LinearLayout.LayoutParams(Theme.dp(this, dp), Theme.dp(this, dp)); }

    private LinearLayout.LayoutParams transportLp(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Theme.dp(this, dp), Theme.dp(this, dp));
        lp.setMargins(Theme.dp(this, 2), 0, Theme.dp(this, 2), 0);
        return lp;
    }

    private IconButton tool(int icon, String label, int color, Runnable action) {
        IconButton b = new IconButton(this, icon, label).color(color).scale(0.4f);
        b.setOnClickListener(v -> action.run());
        b.setLayoutParams(new LinearLayout.LayoutParams(Theme.dp(this, 70), Theme.dp(this, 62)));
        return b;
    }

    private void updateUi() {
        if (project == null) return;
        AudioEngine.State st = engine.state();
        boolean idle = st == AudioEngine.State.IDLE;
        playBtn.icon(st == AudioEngine.State.PLAYING ? Icons.PAUSE : Icons.PLAY);
        recBtn.icon(st == AudioEngine.State.RECORDING ? Icons.STOP : Icons.RECORD);
        recBtn.setPulse(st == AudioEngine.State.RECORDING);
        undoBtn.setEnabled(idle && history.canUndo());
        redoBtn.setEnabled(idle && history.canRedo());
        Clip clip = timeline.selectedClip();
        boolean range = timeline.hasRange();
        splitBtn.setEnabled(idle);
        deleteBtn.setEnabled(idle && (clip != null || range));
        rippleBtn.setEnabled(idle && range);
        dupBtn.setEnabled(idle && clip != null);
        fadeBtn.setEnabled(idle && clip != null);
        gainBtn.setEnabled(idle && (clip != null || timeline.selectedTrackOrNull() != null));
        timeText.setTextColor(st == AudioEngine.State.RECORDING ? Theme.RED : Theme.TEXT);
        timeText.setText(Theme.time(engine.position(), SR, true));
        meter.setVisibility(st == AudioEngine.State.RECORDING ? View.VISIBLE : View.GONE);
        hint.setVisibility(st == AudioEngine.State.RECORDING ? View.INVISIBLE : View.VISIBLE);
        if (st != AudioEngine.State.RECORDING) meter.reset();
        if (range) {
            hint.setText("محدد " + Theme.time(timeline.selB - timeline.selA, SR, true) + " — اختر «حذف وسحب» أو أداة من «أدوات»");
        } else if (clip != null) {
            hint.setText("اسحب المقطع لتحريكه، أو اسحب طرفه لقصّه");
        } else if (project.duration() == 0) {
            hint.setText("اضغط الزر الأحمر وابدأ الكلام");
        } else {
            hint.setText("اضغط مطوّلًا على المسار واسحب لتحديد جزء");
        }
        timeline.invalidate();
    }

    private final Choreographer.FrameCallback tick = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long t) {
            if (engine == null || !engine.isBusy()) { ticking = false; updateUi(); return; }
            long pos = engine.position();
            timeText.setText(Theme.time(pos, SR, true));
            timeline.follow(pos);
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private void startTicking() {
        if (ticking) return;
        ticking = true;
        Choreographer.getInstance().postFrameCallback(tick);
    }

    // ------------------------------------------------------------------ engine callbacks

    @Override
    public void onStateChanged(AudioEngine.State state) {
        if (state != AudioEngine.State.RECORDING) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            RecordService.stop(this);
        }
        if (state != AudioEngine.State.IDLE) startTicking();
        updateUi();
    }

    @Override
    public void onLevel(float peak) { meter.set(peak); }

    @Override
    public void onError(String message) { Dialogs.message(this, "تنبيه", message); }

    // ------------------------------------------------------------------ Host

    @Override public Project project() { return project; }

    @Override public Sources sources() { return sources; }

    @Override public AudioEngine engine() { return engine; }

    @Override
    public void onSeek(long pos) {
        pos = Math.max(0, pos);
        AudioEngine.State st = engine.state();
        if (st == AudioEngine.State.RECORDING) return;
        if (st == AudioEngine.State.PLAYING) {
            engine.stop();
            engine.seek(pos);
            engine.play();
        } else {
            engine.seek(pos);
        }
        timeline.ensureVisible(pos);
        updateUi();
    }

    @Override public void onSelectionChanged() { updateUi(); }

    @Override public void beforeEdit() { history.save(project); }

    @Override
    public void afterEdit(boolean structural) {
        engine.projectChanged(project);
        save();
        updateUi();
    }

    @Override
    public void onAddTrack() {
        history.save(project);
        project.addTrack(project.nextTrackName());
        timeline.selectedTrack = project.tracks.size() - 1;
        timeline.selectedClipId = null;
        timeline.clearRange();
        afterEdit(true);
        timeline.ensureTrackVisible(timeline.selectedTrack);
    }

    @Override
    public void onTrackMenu(int i) {
        if (i < 0 || i >= project.tracks.size()) return;
        Track t = project.tracks.get(i);
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.TRACK, Theme.ACCENT2, "إعادة تسمية", null, () ->
                Dialogs.input(this, "اسم المسار", t.name, n -> { history.save(project); t.name = n; afterEdit(true); })));
        items.add(new Dialogs.Item(Icons.VOLUME, Theme.ACCENT, "صوت المسار", Math.round(t.gainDb) + " dB", () -> {
            Dialogs.Slider s = new Dialogs.Slider(this, "مستوى صوت المسار", -24, 12, 72, t.gainDb, v -> fmtDb(v));
            Dialogs.panel(this, t.name, s.view, "تم", () -> { history.save(project); t.gainDb = s.get(); afterEdit(true); }, null, null);
        }));
        if (project.tracks.size() > 1) {
            items.add(new Dialogs.Item(Icons.DELETE, Theme.RED, "حذف المسار", null, () ->
                    Dialogs.confirm(this, "حذف المسار؟", "بيتحذف «" + t.name + "» وكل اللي فيه. تقدر تتراجع.", "حذف", () -> {
                        history.save(project);
                        project.tracks.remove(t);
                        timeline.selectedTrack = Math.max(0, Math.min(timeline.selectedTrack, project.tracks.size() - 1));
                        timeline.selectedClipId = null;
                        timeline.clearRange();
                        afterEdit(true);
                    })));
        }
        Dialogs.sheet(this, t.name, items);
    }

    // ------------------------------------------------------------------ transport

    private void togglePlay() {
        preview.stop();
        switch (engine.state()) {
            case PLAYING: engine.stop(); break;
            case RECORDING: commitTake(engine.stop()); break;
            default:
                if (engine.position() >= project.duration() && project.duration() > 0) engine.seek(0);
                engine.play();
        }
        updateUi();
    }

    private void toggleRecord() {
        preview.stop();
        if (engine.state() == AudioEngine.State.RECORDING) {
            commitTake(engine.stop());
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingRecord = true;
            List<String> perms = new ArrayList<>();
            perms.add(Manifest.permission.RECORD_AUDIO);
            if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS);
            requestPermissions(perms.toArray(new String[0]), REQ_MIC);
            return;
        }
        startRecording();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_MIC) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            if (pendingRecord) startRecording();
        } else {
            Dialogs.message(this, "المايك", "التطبيق يحتاج إذن المايك عشان يسجّل. فعّله من إعدادات الجوال ← التطبيقات ← أوديو ستوديو ← الأذونات.");
        }
        pendingRecord = false;
    }

    private void startRecording() {
        if (engine.state() == AudioEngine.State.PLAYING) engine.stop();
        Track target = timeline.selectedTrackOrNull();
        if (target == null) {
            if (project.tracks.isEmpty()) project.addTrack("مسار 1");
            target = project.tracks.get(0);
            timeline.selectedTrack = 0;
        }
        timeline.selectedClipId = null;
        timeline.clearRange();
        long at = engine.position();
        boolean ok = engine.record(target, at, prefs.audioSource(), findInputDevice(), prefs.playOthers());
        if (ok) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            RecordService.start(this);
            timeline.ensureVisible(at);
            startTicking();
        }
        updateUi();
    }

    private AudioDeviceInfo findInputDevice() {
        int id = prefs.inputDevice();
        if (id == 0) return null;
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return null;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) if (d.getId() == id) return d;
        return null;
    }

    /** Put a finished take on its track. */
    private void commitTake(AudioEngine.Take take) {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        RecordService.stop(this);
        if (take == null) { updateUi(); return; }
        Track t = null;
        for (Track x : project.tracks) if (x.id.equals(take.trackId)) t = x;
        if (t == null) { updateUi(); return; }
        history.save(project);
        Clip c = new Clip();
        c.id = Ids.next();
        c.src = take.sourceId;
        c.srcStart = 0;
        c.start = take.start;
        c.length = take.length;
        c.fadeIn = Edits.EDGE_FADE;
        c.fadeOut = Edits.EDGE_FADE;
        c.clampFades();
        boolean removedAfter = false;
        if (prefs.replaceToEnd()) {
            for (Clip o : t.clips) if (o.end() > c.end()) { removedAfter = true; break; }
            Edits.carve(t, c.start, Long.MAX_VALUE / 4);
            t.clips.add(c);
            t.sort();
        } else {
            Edits.insertOverwrite(t, c);
        }
        afterEdit(true);
        if (removedAfter) Dialogs.toast(this, "سجّلت فوق الكلام القديم وشلت اللي بعده. تقدر تتراجع ↶");
    }

    private void undo() {
        if (engine.isBusy()) return;
        if (history.undo(project)) afterUndoRedo();
    }

    private void redo() {
        if (engine.isBusy()) return;
        if (history.redo(project)) afterUndoRedo();
    }

    private void afterUndoRedo() {
        if (timeline.selectedTrack >= project.tracks.size()) timeline.selectedTrack = project.tracks.size() - 1;
        if (timeline.selectedClip() == null) timeline.selectedClipId = null;
        afterEdit(true);
    }

    // ------------------------------------------------------------------ edits

    private Track selTrack() {
        Track t = timeline.selectedTrackOrNull();
        if (t == null) Dialogs.toast(this, "اختر مسار أول");
        return t;
    }

    private void split() {
        Track t = selTrack();
        if (t == null) return;
        long pos = engine.position();
        if (Edits.clipAt(t, pos) == null) {
            Dialogs.toast(this, "حط المؤشر فوق مقطع في المسار المحدد");
            return;
        }
        history.save(project);
        List<Clip> rights = Edits.splitAt(t, pos);
        if (!rights.isEmpty()) timeline.selectedClipId = rights.get(0).id;
        afterEdit(true);
    }

    private void delete() {
        Track t = selTrack();
        if (t == null) return;
        if (timeline.hasRange()) {
            history.save(project);
            Edits.carve(t, timeline.selA, timeline.selB);
            timeline.clearRange();
            timeline.selectedClipId = null;
            afterEdit(true);
            return;
        }
        Clip c = timeline.selectedClip();
        if (c == null) { Dialogs.toast(this, "اختر مقطع أو حدد جزء"); return; }
        history.save(project);
        t.clips.remove(c);
        timeline.selectedClipId = null;
        afterEdit(true);
    }

    private void rippleDelete() {
        if (!timeline.hasRange()) { Dialogs.toast(this, "حدد جزء أول: اضغط مطوّلًا على المسار واسحب"); return; }
        history.save(project);
        long a = timeline.selA, b = timeline.selB;
        Edits.rippleDelete(project, a, b);
        timeline.clearRange();
        timeline.selectedClipId = null;
        afterEdit(true);
        onSeek(a);
    }

    private void duplicate() {
        Track t = selTrack();
        Clip c = timeline.selectedClip();
        if (t == null || c == null) return;
        history.save(project);
        Clip d = Edits.duplicate(t, c);
        timeline.selectedClipId = d.id;
        afterEdit(true);
    }

    private void fadeDialog() {
        Clip c = timeline.selectedClip();
        if (c == null) { Dialogs.toast(this, "اختر مقطع"); return; }
        float maxS = Math.min(10f, c.length / 2f / SR);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        Dialogs.Slider in = new Dialogs.Slider(this, "ظهور تدريجي", 0, maxS, 100, c.fadeIn / (float) SR, v -> fmtSec(v));
        Dialogs.Slider out = new Dialogs.Slider(this, "اختفاء تدريجي", 0, maxS, 100, c.fadeOut / (float) SR, v -> fmtSec(v));
        box.addView(in.view);
        box.addView(out.view);
        Dialogs.panel(this, "التلاشي", box, "تطبيق", () -> {
            history.save(project);
            c.fadeIn = Math.max(Edits.EDGE_FADE, Math.round(in.get() * SR));
            c.fadeOut = Math.max(Edits.EDGE_FADE, Math.round(out.get() * SR));
            c.clampFades();
            afterEdit(true);
        }, null, null);
    }

    private void gainDialog() {
        Clip c = timeline.selectedClip();
        Track t = timeline.selectedTrackOrNull();
        if (c == null && t == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final boolean onClip = c != null;
        float initial = onClip ? c.gainDb : t.gainDb;
        Dialogs.Slider s = new Dialogs.Slider(this, onClip ? "مستوى المقطع" : "مستوى المسار كامل", -24, 24, 96, initial, v -> fmtDb(v));
        box.addView(s.view);
        box.addView(Dialogs.note(this, "«تطبيع» يرفع الصوت لين أعلى نقطة توصل −1 dB بدون تشويه."));
        TextView norm = Dialogs.button(this, "تطبيع تلقائي", false, () -> {
            float peak = onClip ? clipPeak(c) : trackPeak(t);
            if (peak < 1e-5f) { Dialogs.toast(this, "المقطع صامت"); return; }
            float target = Dsp.gainToDb(Dsp.dbToGain(-1f) / peak);
            s.set(Math.max(-24, Math.min(24, target)));
        });
        box.addView(norm);
        Dialogs.panel(this, onClip ? "مستوى الصوت" : t.name, box, "تطبيق", () -> {
            history.save(project);
            if (onClip) c.gainDb = s.get(); else t.gainDb = s.get();
            afterEdit(true);
        }, null, null);
    }

    /** Peak of the clip's audio before its gain. */
    private float clipPeak(Clip c) {
        float[] buf = new float[65536];
        float peak = 0f;
        for (long p = 0; p < c.length; p += buf.length) {
            int n = (int) Math.min(buf.length, c.length - p);
            sources.read(c.src, c.srcStart + p, buf, 0, n);
            for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs(buf[i]));
        }
        return peak;
    }

    /** Peak of a track (clip gains applied, track gain not). */
    private float trackPeak(Track t) {
        float peak = 0f;
        long from = t.firstStart(), to = t.end();
        for (long p = from; p < to; p += 65536) {
            float[] b = FxRunner.render(t, p, (int) Math.min(65536, to - p), sources);
            peak = Math.max(peak, Dsp.peak(b));
        }
        return peak;
    }

    private static String fmtDb(float v) { return (v > 0 ? "+" : "") + String.format(java.util.Locale.US, "%.1f dB", v); }

    private static String fmtSec(float v) { return String.format(java.util.Locale.US, "%.1f ث", v); }

    // ------------------------------------------------------------------ tools

    private void toolsSheet() {
        if (engine.isBusy()) engine.stop();
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.WAND, Theme.ACCENT, "إزالة الضوضاء بالذكاء الاصطناعي", "يشيل الضجة والمروحة والمكيف ويخلي صوتك", this::denoiseDialog));
        items.add(new Dialogs.Item(Icons.VOICE, Theme.ACCENT2, "مغيّر الهوية", "صوت طبيعي بس ما يتعرّف عليك", this::voiceDialog));
        items.add(new Dialogs.Item(Icons.GATE, Theme.GREEN, "بوابة الضوضاء", "تكتم الضجة الخفيفة بين الكلام", this::gateDialog));
        if (timeline.hasRange())
            items.add(new Dialogs.Item(Icons.SILENCE, Theme.AMBER, "كتم الجزء المحدد", "يحوّل الجزء المحدد لصمت", this::silenceRange));
        items.add(new Dialogs.Item(Icons.IMPORT, Theme.TEXT2, "استيراد ملفات صوت", "صوت أو فيديو، ملف أو أكثر", this::pickImport));
        items.add(new Dialogs.Item(Icons.PLUS, Theme.TEXT2, "مسار جديد", null, this::onAddTrack));
        items.add(new Dialogs.Item(Icons.EXPORT, Theme.ACCENT2, "تصدير", "M4A لليوتيوب أو WAV", this::exportDialog));
        items.add(new Dialogs.Item(Icons.SETTINGS, Theme.TEXT2, "الإعدادات", "المايك وطريقة التسجيل", this::settingsDialog));
        Dialogs.sheet(this, "الأدوات", items);
    }

    /** What an effect applies to. */
    private static final class Target {
        Track track;
        /** Copy of the track for background threads. */
        Track snapshot;
        long from, to;
        String label;
    }

    private Target target() {
        Track t = selTrack();
        if (t == null) return null;
        Target g = new Target();
        g.track = t;
        if (timeline.hasRange()) {
            g.from = timeline.selA; g.to = timeline.selB; g.label = "على الجزء المحدد (" + Theme.time(g.to - g.from, SR, true) + ")";
        } else if (timeline.selectedClip() != null) {
            Clip c = timeline.selectedClip();
            g.from = c.start; g.to = c.end(); g.label = "على المقطع المحدد (" + Theme.time(c.length, SR, true) + ")";
        } else {
            g.from = t.firstStart(); g.to = t.end(); g.label = "على «" + t.name + "» كامل (" + Theme.time(g.to - g.from, SR, true) + ")";
        }
        if (g.to <= g.from) { Dialogs.toast(this, "المسار المحدد فاضي"); return null; }
        g.snapshot = t.copy();
        return g;
    }

    private Track trackById(String id) {
        for (Track t : project.tracks) if (t.id.equals(id)) return t;
        return null;
    }

    private void silenceRange() {
        Track t = selTrack();
        if (t == null || !timeline.hasRange()) return;
        history.save(project);
        Edits.carve(t, timeline.selA, timeline.selB);
        afterEdit(true);
    }

    private byte[] loadDenoiseModel() throws IOException {
        if (denoiseModel != null) return denoiseModel;
        try (InputStream in = getAssets().open("denoiser_dfn3.onnx")) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(14 << 20);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            denoiseModel = out.toByteArray();
        }
        return denoiseModel;
    }

    private interface FxFactory { BlockFx create() throws Exception; }

    private static int threads() { return Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)); }

    private void denoiseDialog() {
        Target g = target();
        if (g == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Dialogs.note(this, g.label));
        Dialogs.Slider strength = new Dialogs.Slider(this, "القوة", 0, 100, 100, project.denoiseStrength * 100, v -> Math.round(v) + "%");
        box.addView(strength.view);
        box.addView(Dialogs.note(this, "100% ينظّف بالكامل. لو حسيت الصوت صار «معدني» نزّلها شوي (80–90%)."));
        FxFactory f = () -> new DeepFilter(loadDenoiseModel(), strength.get() / 100f, threads());
        box.addView(previewRow(g, f));
        Dialogs.panel(this, "إزالة الضوضاء", box, "تطبيق", () -> {
            project.denoiseStrength = strength.get() / 100f;
            apply(g, "جاري تنظيف الصوت…", f);
        }, "إغلاق", null).setOnDismissListener(d -> preview.stop());
    }

    private void gateDialog() {
        Target g = target();
        if (g == null) return;
        float[] probe = FxRunner.render(g.snapshot, g.from, (int) Math.min(g.to - g.from, 30L * SR), sources);
        float auto = NoiseGate.estimateThresholdDb(probe, SR);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Dialogs.note(this, g.label));
        Dialogs.Slider thr = new Dialogs.Slider(this, "الحد (أي شي أهدى منه ينكتم)", -80, -10, 140, auto, v -> Math.round(v) + " dB");
        Dialogs.Slider red = new Dialogs.Slider(this, "مقدار الكتم", -60, 0, 60, -30, v -> Math.round(v) + " dB");
        final float[] release = {150f};
        box.addView(thr.view);
        box.addView(red.view);
        box.addView(Dialogs.note(this, "سرعة الإغلاق"));
        box.addView(Dialogs.chips(this, new String[]{"ناعم", "متوسط", "سريع"}, 1, i -> release[0] = i == 0 ? 300f : i == 1 ? 150f : 60f));
        box.addView(Dialogs.note(this, "الحد محسوب تلقائيًا من صوتك (" + Math.round(auto) + " dB). جرّب المعاينة قبل التطبيق."));
        FxFactory f = () -> {
            NoiseGate.Params p = new NoiseGate.Params();
            p.thresholdDb = thr.get();
            p.reductionDb = red.get();
            p.releaseMs = release[0];
            return new NoiseGate(SR, p);
        };
        box.addView(previewRow(g, f));
        Dialogs.panel(this, "بوابة الضوضاء", box, "تطبيق", () -> apply(g, "جاري تطبيق البوابة…", f), "إغلاق", null)
                .setOnDismissListener(d -> preview.stop());
    }

    private static final String[] VOICE_PRESETS = {"خفيف", "متوسط", "أعمق", "أنعم"};
    private static final float[][] VOICE_VALUES = {
            {-1f, 0.95f, 0.3f, 0f},
            {-2f, 0.92f, 0.4f, 0f},
            {-3.5f, 0.88f, 0.4f, -1f},
            {1.5f, 1.07f, 0.4f, 0.5f}};

    private void voiceDialog() {
        Target g = target();
        if (g == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Dialogs.note(this, g.label));
        Dialogs.Slider pitch = new Dialogs.Slider(this, "الطبقة", -6, 6, 48, project.voicePitch,
                v -> (v > 0 ? "+" : "") + String.format(java.util.Locale.US, "%.1f", v));
        Dialogs.Slider formant = new Dialogs.Slider(this, "خامة الصوت (حجم الحنجرة)", -20, 20, 40, (project.voiceFormant - 1f) * 100f,
                v -> (v > 0 ? "+" : "") + Math.round(v) + "%");
        Dialogs.Slider variation = new Dialogs.Slider(this, "تمويه إضافي", 0, 1, 20, project.voiceVariation,
                v -> Math.round(v * 100) + "%");
        Dialogs.Slider tilt = new Dialogs.Slider(this, "دفء ↔ حدّة", -4, 4, 32, project.voiceTilt,
                v -> (v > 0 ? "+" : "") + String.format(java.util.Locale.US, "%.1f", v));
        int preset = -1;
        for (int i = 0; i < VOICE_VALUES.length; i++) {
            float[] pv = VOICE_VALUES[i];
            if (Math.abs(pv[0] - project.voicePitch) < 0.01f && Math.abs(pv[1] - project.voiceFormant) < 0.005f) preset = i;
        }
        box.addView(Dialogs.chips(this, VOICE_PRESETS, preset, i -> {
            float[] pv = VOICE_VALUES[i];
            pitch.set(pv[0]);
            formant.set((pv[1] - 1f) * 100f);
            variation.set(pv[2]);
            tilt.set(pv[3]);
        }));
        box.addView(pitch.view);
        box.addView(formant.view);
        box.addView(variation.view);
        box.addView(tilt.view);
        box.addView(Dialogs.note(this, "يغيّر الطبقة وخامة الصوت مع تمويه عشوائي ثابت لهذا المشروع، فيطلع صوت طبيعي ما ينعرف ولا ينرجع بسهولة. استخدم نفس الإعداد في كل تسجيلاتك عشان يبقى «صوت القناة» واحد."));
        FxFactory f = () -> {
            VoiceIdentity.Params p = new VoiceIdentity.Params();
            p.pitch = pitch.get();
            p.formant = 1f + formant.get() / 100f;
            p.variation = variation.get();
            p.tilt = tilt.get();
            p.seed = project.voiceSeed;
            return new VoiceIdentity(SR, p);
        };
        box.addView(previewRow(g, f));
        Dialogs.panel(this, "مغيّر الهوية", box, "تطبيق", () -> {
            project.voicePitch = pitch.get();
            project.voiceFormant = 1f + formant.get() / 100f;
            project.voiceVariation = variation.get();
            project.voiceTilt = tilt.get();
            apply(g, "جاري تغيير الصوت…", f);
        }, "إغلاق", null).setOnDismissListener(d -> preview.stop());
    }

    /** "Preview" and "Original" buttons for the first seconds of the target. */
    private View previewRow(Target g, FxFactory f) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, Theme.dp(this, 10), 0, 0);
        TextView status = Theme.text(this, "", 12.5f, Theme.TEXT2, false);
        TextView after = Dialogs.button(this, "▶ اسمع النتيجة", true, () -> previewRun(g, f, false, status));
        TextView before = Dialogs.button(this, "الأصلي", false, () -> previewRun(g, null, true, status));
        row.addView(after);
        View gap = new View(this);
        row.addView(gap, new LinearLayout.LayoutParams(Theme.dp(this, 8), 1));
        row.addView(before);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(row);
        status.setPadding(0, Theme.dp(this, 6), 0, 0);
        col.addView(status);
        return col;
    }

    private final AtomicBoolean previewBusy = new AtomicBoolean();

    private void previewRun(Target g, FxFactory f, boolean original, TextView status) {
        preview.stop();
        if (!previewBusy.compareAndSet(false, true)) return;
        status.setText(original ? "" : "جاري التحضير…");
        final long ctx = FxRunner.defaultContext();
        worker.execute(() -> {
            String err = null;
            try {
                int n = (int) Math.min(g.to - g.from, 10L * SR);
                long start = Math.max(0, g.from - (original ? 0 : ctx));
                int lead = (int) (g.from - start);
                float[] in = FxRunner.render(g.snapshot, start, lead + n, sources);
                float[] out;
                if (original) out = in;
                else {
                    BlockFx fx = f.create();
                    try {
                        out = BlockFx.runArray(fx, in, Progress.NONE);
                    } finally {
                        if (fx instanceof AutoCloseable) try { ((AutoCloseable) fx).close(); } catch (Exception ignored) { }
                    }
                }
                float[] clip = java.util.Arrays.copyOfRange(out, lead, lead + n);
                preview.play(clip);
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            previewBusy.set(false);
            final String fe = err;
            runOnUiThread(() -> status.setText(fe == null ? (original ? "تسمع الأصلي (أول ١٠ ثواني)" : "تسمع النتيجة (أول ١٠ ثواني)") : "خطأ: " + fe));
        });
    }

    /** Process the target in the background and replace it with the result. */
    private void apply(Target g, String title, FxFactory f) {
        preview.stop();
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(this, title, () -> cancelled.set(true));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        worker.execute(() -> {
            String err = null, src = null;
            BlockFx fx = null;
            try {
                fx = f.create();
                src = FxRunner.process(g.snapshot, g.from, g.to, FxRunner.defaultContext(), fx, sources, frac -> {
                    card.update(frac);
                    return !cancelled.get();
                });
            } catch (Progress.Cancelled e) {
                err = null;
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            } finally {
                if (fx instanceof AutoCloseable) try { ((AutoCloseable) fx).close(); } catch (Exception ignored) { }
            }
            final String fe = err, fs = src;
            runOnUiThread(() -> {
                card.dismiss();
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (fe != null) { Dialogs.message(this, "ما زبطت", fe); return; }
                if (fs == null || cancelled.get()) return;
                Track live = trackById(g.track.id);
                if (live == null) return;
                history.save(project);
                Clip c = FxRunner.replace(live, g.from, g.to, fs);
                timeline.selectedClipId = timeline.hasRange() ? null : c.id;
                afterEdit(true);
                Dialogs.toast(this, "تم ✓  (تقدر تتراجع ↶)");
            });
        });
    }

    // ------------------------------------------------------------------ import

    private void pickImport() {
        if (engine.isBusy()) engine.stop();
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, REQ_IMPORT);
        } catch (RuntimeException e) {
            Dialogs.message(this, "استيراد", "ما لقيت تطبيق لاختيار الملفات.");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_IMPORT || res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return;
        if (uris.size() == 1) { runImport(uris, false); return; }
        final int[] choice = {0};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Dialogs.note(this, "اخترت " + uris.size() + " ملفات. وين أحطها؟"));
        box.addView(Dialogs.chips(this, new String[]{"ورا بعض في مسار واحد", "كل ملف بمسار"}, 0, i -> choice[0] = i));
        Dialogs.panel(this, "استيراد", box, "استيراد", () -> runImport(uris, choice[0] == 1), "إلغاء", null);
    }

    private void runImport(List<Uri> uris, boolean trackPerFile) {
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(this, "جاري الاستيراد…", () -> cancelled.set(true));
        final long at = engine.position();
        worker.execute(() -> {
            List<String> ids = new ArrayList<>(), names = new ArrayList<>();
            String err = null;
            try {
                for (int i = 0; i < uris.size(); i++) {
                    final int k = i;
                    Uri u = uris.get(i);
                    names.add(Importer.displayName(this, u));
                    ids.add(Importer.importUri(this, u, sources, f -> {
                        card.update((k + f) / uris.size());
                        return !cancelled.get();
                    }));
                }
            } catch (Progress.Cancelled e) {
                err = null;
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String fe = err;
            runOnUiThread(() -> {
                card.dismiss();
                if (!ids.isEmpty()) placeImports(ids, names, at, trackPerFile);
                if (fe != null) Dialogs.message(this, "ما قدرت أستورد", fe);
            });
        });
    }

    private void placeImports(List<String> ids, List<String> names, long at, boolean trackPerFile) {
        history.save(project);
        Track sel = timeline.selectedTrackOrNull();
        Track target;
        if (!trackPerFile && sel != null && sel.clips.isEmpty()) target = sel;
        else if (!trackPerFile) target = project.addTrack(names.get(0));
        else target = null;
        long pos = at;
        for (int i = 0; i < ids.size(); i++) {
            Track t = target;
            if (t == null) {
                if (i == 0 && sel != null && sel.clips.isEmpty()) { t = sel; t.name = names.get(i); }
                else t = project.addTrack(names.get(i));
            }
            Clip c = new Clip();
            c.id = Ids.next();
            c.src = ids.get(i);
            c.srcStart = 0;
            c.length = sources.length(c.src);
            c.start = trackPerFile ? at : pos;
            c.fadeIn = Edits.EDGE_FADE;
            c.fadeOut = Edits.EDGE_FADE;
            c.clampFades();
            if (c.length <= 0) continue;
            Edits.insertOverwrite(t, c);
            pos = c.end();
            timeline.selectedTrack = project.tracks.indexOf(t);
            timeline.selectedClipId = c.id;
        }
        afterEdit(true);
        timeline.ensureTrackVisible(timeline.selectedTrack);
        timeline.zoomToFit();
    }

    // ------------------------------------------------------------------ export

    private void exportDialog() {
        if (engine.isBusy()) engine.stop();
        if (project.duration() == 0) { Dialogs.toast(this, "ما فيه صوت للتصدير"); return; }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final boolean[] wav = {prefs.exportWav()};
        box.addView(Dialogs.note(this, "الصيغة"));
        box.addView(Dialogs.chips(this, new String[]{"M4A (لليوتيوب والجوال)", "WAV (جودة كاملة)"}, wav[0] ? 1 : 0, i -> wav[0] = i == 1));
        final boolean[] range = {false};
        if (timeline.hasRange()) {
            box.addView(Dialogs.note(this, "الجزء"));
            box.addView(Dialogs.chips(this, new String[]{"المشروع كامل", "الجزء المحدد فقط"}, 0, i -> range[0] = i == 1));
        }
        Switch loud = styledSwitch("توحيد الصوت لليوتيوب (‎−14 LUFS)", prefs.exportLoud());
        box.addView(loud);
        box.addView(Dialogs.note(this, "يخلي مستوى صوتك مثل فيديوهات يوتيوب، بدون تشويه. الملف ينحفظ في مجلد Music/AudioStudio."));
        Dialogs.panel(this, "تصدير", box, "تصدير", () -> {
            prefs.exportWav(wav[0]);
            prefs.exportLoud(loud.isChecked());
            long from = range[0] ? timeline.selA : 0;
            long to = range[0] ? timeline.selB : project.duration();
            runExport(from, to, wav[0] ? Exporter.Format.WAV : Exporter.Format.M4A, loud.isChecked() ? -14f : Float.NaN);
        }, "إلغاء", null);
    }

    private void runExport(long from, long to, Exporter.Format fmt, float lufs) {
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(this, "جاري التصدير…", () -> cancelled.set(true));
        final List<Track> snapshot = new ArrayList<>();
        for (Track t : project.tracks) snapshot.add(t.copy());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        worker.execute(() -> {
            Exporter.Result r = null;
            String err = null;
            try {
                r = Exporter.export(this, snapshot, sources, from, to, project.name, fmt, lufs, f -> {
                    card.update(f);
                    return !cancelled.get();
                });
            } catch (Progress.Cancelled e) {
                err = null;
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final Exporter.Result fr = r;
            final String fe = err;
            runOnUiThread(() -> {
                card.dismiss();
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (fe != null) { Dialogs.message(this, "ما زبط التصدير", fe); return; }
                if (fr == null) return;
                String msg = "انحفظ في Music/AudioStudio باسم:\n" + fr.name;
                if (!Float.isNaN(lufs) && fr.loudnessBefore > -69f)
                    msg += String.format(java.util.Locale.US, "\n\nمستوى الصوت: %.1f ← %.1f LUFS", fr.loudnessBefore, fr.loudnessAfter);
                TextView t = Theme.text(this, msg, 14.5f, Theme.TEXT2, false);
                t.setLineSpacing(0, 1.25f);
                Dialogs.panel(this, "تم التصدير ✓", t, "مشاركة", () -> share(fr), "تمام", null);
            });
        });
    }

    private void share(Exporter.Result r) {
        Intent s = new Intent(Intent.ACTION_SEND);
        s.setType(r.name.endsWith(".wav") ? "audio/x-wav" : "audio/mp4");
        s.putExtra(Intent.EXTRA_STREAM, r.uri);
        s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(s, "مشاركة")); } catch (RuntimeException ignored) { }
    }

    // ------------------------------------------------------------------ settings

    private Switch styledSwitch(String label, boolean checked) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextColor(Theme.TEXT);
        s.setTextSize(14);
        s.setChecked(checked);
        s.setPadding(0, Theme.dp(this, 8), 0, Theme.dp(this, 8));
        int[][] states = {{android.R.attr.state_checked}, {}};
        s.setThumbTintList(new ColorStateList(states, new int[]{Theme.ACCENT, Theme.TEXT2}));
        s.setTrackTintList(new ColorStateList(states, new int[]{Theme.alpha(Theme.ACCENT, 0.5f), Theme.STROKE}));
        return s;
    }

    private void settingsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Dialogs.note(this, "نوع المايك"));
        final int[] mic = {prefs.micMode()};
        box.addView(Dialogs.chips(this, new String[]{"عادي", "خام", "أداء"}, mic[0], i -> mic[0] = i));
        box.addView(Dialogs.note(this, "«خام» يسجّل بدون معالجة الجوال (أنقى لو بتنظّف الصوت بالذكاء الاصطناعي). «أداء» أقل تأخير."));

        AudioManager am = getSystemService(AudioManager.class);
        List<String> names = new ArrayList<>();
        List<Integer> idsList = new ArrayList<>();
        names.add("تلقائي");
        idsList.add(0);
        if (am != null) for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            String n = deviceName(d);
            if (n == null) continue;
            names.add(n);
            idsList.add(d.getId());
        }
        final int[] dev = {Math.max(0, idsList.indexOf(prefs.inputDevice()))};
        if (names.size() > 1) {
            box.addView(Dialogs.note(this, "مصدر الصوت"));
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.addView(Dialogs.chips(this, names.toArray(new String[0]), dev[0], i -> dev[0] = i));
            box.addView(hs);
        }
        Switch replace = styledSwitch("التسجيل فوق كلام قديم يشيل اللي بعده", prefs.replaceToEnd());
        box.addView(replace);
        box.addView(Dialogs.note(this, "مفيد لما تخطي: ترجع للمكان وتكمل، والباقي القديم ينشال."));
        Switch others = styledSwitch("شغّل باقي المسارات وقت التسجيل", prefs.playOthers());
        box.addView(others);
        box.addView(Dialogs.note(this, "استخدم سماعة عشان الصوت ما يدخل المايك."));
        Dialogs.panel(this, "الإعدادات", box, "حفظ", () -> {
            prefs.micMode(mic[0]);
            prefs.inputDevice(idsList.get(dev[0]));
            prefs.replaceToEnd(replace.isChecked());
            prefs.playOthers(others.isChecked());
        }, "إلغاء", null);
    }

    private static String deviceName(AudioDeviceInfo d) {
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return "مايك الجوال";
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_ACCESSORY: return "USB: " + d.getProductName();
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "سماعة سلكية";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return "بلوتوث: " + d.getProductName();
            default: return null;
        }
    }
}
