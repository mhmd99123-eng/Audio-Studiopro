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
import com.mohammed.audiostudio.audio.SfxStore;
import com.mohammed.audiostudio.audio.Sources;
import com.mohammed.audiostudio.dsp.AutoTune;
import com.mohammed.audiostudio.dsp.BlockFx;
import com.mohammed.audiostudio.audio.Calibrator;
import com.mohammed.audiostudio.dsp.DeReverb;
import com.mohammed.audiostudio.dsp.Blend;
import com.mohammed.audiostudio.dsp.NoiseReduce;
import com.mohammed.audiostudio.dsp.PauseFinder;
import com.mohammed.audiostudio.dsp.DeHum;
import com.mohammed.audiostudio.dsp.DeClick;
import com.mohammed.audiostudio.dsp.Space;
import com.mohammed.audiostudio.dsp.Tempo;
import com.mohammed.audiostudio.ui.WavePicker;
import com.mohammed.audiostudio.ui.WaveTools;
import com.mohammed.audiostudio.dsp.DeepFilter;
import com.mohammed.audiostudio.model.ChainConfig;
import com.mohammed.audiostudio.model.Marker;
import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.dsp.Dynamics;
import com.mohammed.audiostudio.dsp.Loudness;
import com.mohammed.audiostudio.dsp.OfflineFx;
import com.mohammed.audiostudio.dsp.NoiseGate;
import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.dsp.ThroatSoften;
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
    private static final int REQ_MIC = 1, REQ_IMPORT = 2, REQ_SFX = 3;
    private static final int SR = Project.SAMPLE_RATE;

    private ProjectStore store;
    private Project project;
    private History history;
    private Session session;
    private Sources sources;
    private AudioEngine engine;
    private Prefs prefs;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final PreviewPlayer preview = new PreviewPlayer();
    private static byte[] denoiseModel;

    private TimelineView timeline;
    private TextView title, timeText, tenthText, hint, micText, countdown;
    private LinearLayout micChip;
    private IconButton micIcon;
    private LevelMeter meter;
    private IconButton playBtn, recBtn, undoBtn, redoBtn;
    private IconButton selectBtn, pasteBtn, beatBtn, joinBtn, clipJoinBtn, takesBtn;
    /** The next recording on a selected part goes round and round it (several takes). */
    private boolean punchLoopNext;
    private int shownPass = -1;
    /** The three bottom bars share one place of a fixed height, so the timeline never jumps. */
    private View mainBar, clipBar, rangeBar, shownBar;
    private View snack;
    private TextView snackText;
    private SfxStore sfx;
    private int sfxTab, toolsTab;
    private long lastNudge;
    private String lastNudgeClip;
    private long playUntil = -1;
    private boolean resumeAfterScrub;
    private final List<View> editButtons = new ArrayList<>();
    private IconButton splitBtn;
    private boolean pendingRecord;
    private boolean latencyHinted;
    private boolean ticking;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new ProjectStore(getFilesDir());
        prefs = new Prefs(this);
        sfx = new SfxStore(this);
        String id = getIntent().getStringExtra("id");
        session = id == null ? null : Session.open(this, id);
        if (session == null) { finish(); return; }
        session.attach();
        project = session.project;
        sources = session.sources;
        engine = session.engine;
        history = session.history;
        engine.setListener(this);
        session.onTakeCommitted = () -> runOnUiThread(this::afterTake);
        getWindow().setStatusBarColor(Theme.BG);
        getWindow().setNavigationBarColor(Theme.BG);
        setContentView(buildUi());
        if (project.beatMode && project.tracks.size() > 1) timeline.selectedTrack = project.tracks.size() - 1;
        timeline.post(() -> {
            timeline.defaultZoom();
            updateUi();
            if (engine.isBusy()) startTicking();
        });
        AudioManager am = getSystemService(AudioManager.class);
        if (am != null) am.registerAudioDeviceCallback(deviceCallback, null);
    }

    private final android.media.AudioDeviceCallback deviceCallback = new android.media.AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { updateMicChip(); }

        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { updateMicChip(); }
    };

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String id = intent.getStringExtra("id");
        if (id != null && !id.equals(project.id)) {
            finish();
            startActivity(new Intent(this, EditorActivity.class).putExtra("id", id));
        }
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
        if (sfx != null) sfx.shutdown();
        if (session == null) return;
        AudioManager am = getSystemService(AudioManager.class);
        if (am != null) am.unregisterAudioDeviceCallback(deviceCallback);
        engine.setListener(null);
        session.onTakeCommitted = null;
        save();
        // A running recording keeps going in the background (see RecordService).
        session.detach();
        worker.shutdown();
    }

    @Override
    public void onBackPressed() {
        if (engine.state() == AudioEngine.State.RECORDING) {
            TextView t = Theme.text(this, "التسجيل شغّال. تبيه يكمل بالخلفية؟ تقدر توقفه من الإشعار.", 15, Theme.TEXT2, false);
            t.setLineSpacing(0, 1.25f);
            Dialogs.panel(this, "التسجيل شغّال", t, "إيقاف وحفظ", () -> {
                commitTake(engine.stop());
                finish();
            }, "يكمل بالخلفية", this::finish);
            return;
        }
        super.onBackPressed();
    }

    private void save() {
        if (session != null) session.save();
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
        int tp = Theme.dp(this, 6);
        top.setPadding(tp, tp, Theme.dp(this, 14), tp);
        IconButton back = new IconButton(this, Icons.BACK, null).scale(0.42f);
        back.setContentDescription("رجوع");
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
        undoBtn.setContentDescription("تراجع");
        undoBtn.setOnClickListener(v -> undo());
        top.addView(undoBtn, sq(44));
        redoBtn = new IconButton(this, Icons.REDO, null).scale(0.45f);
        redoBtn.setContentDescription("إعادة");
        redoBtn.setOnClickListener(v -> redo());
        top.addView(redoBtn, sq(44));
        TextView export = Dialogs.pill(this, "تصدير", true, () -> { });
        export.setTextSize(14);
        export.setMinWidth(0);
        export.setContentDescription("تصدير");
        export.setOnClickListener(v -> exportDialog());
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Theme.dp(this, 38));
        elp.setMarginStart(Theme.dp(this, 8));
        top.addView(export, elp);
        root.addView(top);

        // Time, and under it one line: the microphone, or what can be done with the selection
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(Gravity.CENTER_HORIZONTAL);
        info.setPadding(0, Theme.dp(this, 8), 0, Theme.dp(this, 6));
        LinearLayout clock = new LinearLayout(this);
        clock.setOrientation(LinearLayout.HORIZONTAL);
        clock.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        clock.setBaselineAligned(true);
        android.graphics.Typeface thin = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL);
        timeText = Theme.text(this, "00:00", 46, Theme.TEXT, false);
        tenthText = Theme.text(this, ".0", 26, Theme.TEXT3, false);
        for (TextView t : new TextView[]{timeText, tenthText}) {
            t.setTypeface(thin);
            t.setFontFeatureSettings("tnum");
            t.setIncludeFontPadding(false);
            clock.addView(t);
        }
        info.addView(clock, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout line = new FrameLayout(this);
        hint = Theme.text(this, "", 13, Theme.TEXT2, false);
        hint.setGravity(Gravity.CENTER);
        hint.setSingleLine(true);
        line.addView(hint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        micChip = new LinearLayout(this);
        micChip.setOrientation(LinearLayout.HORIZONTAL);
        micChip.setGravity(Gravity.CENTER_VERTICAL);
        micChip.setPadding(Theme.dp(this, 12), 0, Theme.dp(this, 12), 0);
        micChip.setBackground(Theme.pressable(Theme.rounded(0, 0), Theme.dpf(this, 15)));
        micIcon = new IconButton(this, Icons.MIC, null).color(Theme.TEXT2).scale(0.7f);
        micIcon.setClickable(false);
        micChip.addView(micIcon, new LinearLayout.LayoutParams(Theme.dp(this, 20), Theme.dp(this, 20)));
        micText = Theme.text(this, "", 13, Theme.TEXT2, false);
        micText.setPadding(0, 0, Theme.dp(this, 4), 0);
        micChip.addView(micText);
        micChip.setOnClickListener(v -> micSheet());
        line.addView(micChip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 30));
        llp.topMargin = Theme.dp(this, 2);
        info.addView(line, llp);
        meter = new LevelMeter(this);
        meter.setVisibility(View.INVISIBLE);
        info.addView(meter, new LinearLayout.LayoutParams(Theme.dp(this, 220), Theme.dp(this, 6)));
        root.addView(info);

        // Timeline
        timeline = new TimelineView(this, this);
        FrameLayout tlBox = new FrameLayout(this);
        tlBox.addView(timeline, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        countdown = Theme.text(this, "", 96, Theme.TEXT, true);
        countdown.setGravity(Gravity.CENTER);
        countdown.setBackgroundColor(Theme.alpha(Theme.BG, 0.6f));
        countdown.setVisibility(View.GONE);
        tlBox.addView(countdown, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(tlBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Message with an undo button, over the bottom of the timeline
        snack = buildSnack();
        FrameLayout.LayoutParams snlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        int sm = Theme.dp(this, 10);
        snlp.setMargins(sm, 0, sm, sm);
        tlBox.addView(snack, snlp);

        // One bar at the bottom: it shows what fits what is selected
        mainBar = buildMainBar();
        clipBar = buildClipBar();
        rangeBar = buildRangeBar();
        FrameLayout bars = new FrameLayout(this);
        for (View v : new View[]{mainBar, clipBar, rangeBar}) {
            bars.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            v.setVisibility(v == mainBar ? View.VISIBLE : View.GONE);
        }
        shownBar = mainBar;
        root.addView(bars, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 76)));

        // Transport: one floating bar
        LinearLayout tr = new LinearLayout(this);
        tr.setOrientation(LinearLayout.HORIZONTAL);
        tr.setGravity(Gravity.CENTER_VERTICAL);
        tr.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        tr.setBackground(Theme.rounded(Theme.SURFACE, Theme.dpf(this, 40)));
        tr.setPadding(Theme.dp(this, 10), 0, Theme.dp(this, 10), 0);
        IconButton rew = new IconButton(this, Icons.BACK5, null).scale(0.56f);
        rew.setContentDescription("رجوع 5 ثواني");
        rew.setOnClickListener(v -> onSeek(Math.max(0, engine.position() - 5L * SR)));
        playBtn = new IconButton(this, Icons.PLAY, null).background(Theme.SURFACE2).scale(0.46f);
        playBtn.setContentDescription("تشغيل");
        playBtn.setOnClickListener(v -> togglePlay());
        recBtn = new IconButton(this, Icons.RECORD, null).color(0xFFFFFFFF).background(Theme.RED).scale(0.6f);
        recBtn.setContentDescription("تسجيل");
        recBtn.setOnClickListener(v -> toggleRecord());
        IconButton toStart = new IconButton(this, Icons.TO_START, null).background(Theme.SURFACE2).scale(0.4f);
        toStart.setContentDescription("البداية");
        toStart.setOnClickListener(v -> onSeek(0));
        IconButton fwd = new IconButton(this, Icons.FWD5, null).scale(0.56f);
        fwd.setContentDescription("تقديم 5 ثواني");
        fwd.setOnClickListener(v -> onSeek(Math.min(project.duration(), engine.position() + 5L * SR)));
        IconButton[] keys = {rew, playBtn, recBtn, toStart, fwd};
        int[] sizes = {50, 56, 70, 56, 50};
        for (int i = 0; i < keys.length; i++) {
            FrameLayout cell = new FrameLayout(this);
            cell.addView(keys[i], new FrameLayout.LayoutParams(Theme.dp(this, sizes[i]), Theme.dp(this, sizes[i]), Gravity.CENTER));
            tr.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 80));
        trlp.setMargins(Theme.dp(this, 14), Theme.dp(this, 4), Theme.dp(this, 14), Theme.dp(this, 14));
        root.addView(tr, trlp);
        return root;
    }

    private LinearLayout.LayoutParams sq(int dp) { return new LinearLayout.LayoutParams(Theme.dp(this, dp), Theme.dp(this, dp)); }

    private void showTime(long pos) {
        String s = Theme.time(pos, SR, true);
        int dot = s.lastIndexOf('.');
        timeText.setText(s.substring(0, dot));
        tenthText.setText(s.substring(dot));
    }

    private IconButton tool(int icon, String label, int color, Runnable action) {
        IconButton b = new IconButton(this, icon, label).color(color).scale(0.5f);
        b.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            action.run();
        });
        b.setLayoutParams(new LinearLayout.LayoutParams(Theme.dp(this, 62), ViewGroup.LayoutParams.MATCH_PARENT));
        return b;
    }

    /** A tool that changes the project, so it is off while playing or recording. */
    private IconButton editTool(int icon, String label, int color, Runnable action) {
        IconButton b = tool(icon, label, color, action);
        editButtons.add(b);
        return b;
    }

    /** Nothing selected: everything fits on the screen without scrolling. */
    private View buildMainBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(Theme.dp(this, 4), Theme.dp(this, 7), Theme.dp(this, 4), Theme.dp(this, 5));
        splitBtn = tool(Icons.SPLIT, "تقسيم", Theme.TEXT, this::split);
        selectBtn = tool(Icons.SELECT, "تحديد", Theme.TEXT, this::toggleSelectMode);
        joinBtn = tool(Icons.JOIN, "دمج", Theme.TEXT, this::joinPieces);
        pasteBtn = tool(Icons.IMPORT, "لصق", Theme.TEXT, this::paste);
        beatBtn = tool(Icons.NOTE, "الإيقاع", Theme.TEXT, () -> {
            Track bt = firstLoopTrack();
            if (bt == null) { Dialogs.toast(this, "ما فيه مسار إيقاع"); return; }
            beatPanel(bt);
        });
        View[] all = {tool(Icons.WAND, "أدوات", Theme.TEXT, this::toolsSheet),
                tool(Icons.SFX, "مؤثرات", Theme.TEXT, this::sfxSheet),
                selectBtn, splitBtn, pasteBtn, joinBtn, beatBtn,
                tool(Icons.HEADPHONES, "السماعة", Theme.TEXT, this::headphonesPanel),
                tool(Icons.MORE, "المزيد", Theme.TEXT, this::moreSheet)};
        for (View v : all) {
            v.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            bar.addView(v);
        }
        return bar;
    }

    /** Let go of the clip. After an effect was placed, go back to the voice so the tools work on it. */
    private void doneWithClip() {
        timeline.selectedClipId = null;
        Track t = timeline.selectedTrackOrNull();
        if (t != null && t.sfx) {
            int v = voiceTrack();
            if (v >= 0) timeline.selectedTrack = v;
        }
        updateUi();
    }

    /** First track that holds recordings (not effects, beat or metronome), or -1. */
    private int voiceTrack() {
        for (int i = 0; i < project.tracks.size(); i++) {
            Track t = project.tracks.get(i);
            if (!t.sfx && !t.click && !t.loop) return i;
        }
        return -1;
    }

    private View buildClipBar() {
        clipJoinBtn = editTool(Icons.JOIN, "دمج", Theme.TEXT, this::joinPieces);
        takesBtn = editTool(Icons.TAKES, "المحاولات", Theme.ACCENT2, this::takesPanel);
        return scrollBar(
                tool(Icons.CHECK, "تم", Theme.ACCENT2, this::doneWithClip),
                takesBtn,
                editTool(Icons.SPLIT, "تقسيم", Theme.TEXT, this::split),
                editTool(Icons.DELETE, "حذف", Theme.RED, this::delete),
                clipJoinBtn,
                editTool(Icons.VOLUME, "مستوى", Theme.TEXT, this::gainDialog),
                tool(Icons.WAND, "أدوات", Theme.TEXT, this::toolsSheet),
                editTool(Icons.FADE, "تلاشي", Theme.TEXT, this::fadeDialog),
                editTool(Icons.DUPLICATE, "تكرار", Theme.TEXT, this::duplicate),
                editTool(Icons.TO_START, "للمؤشر", Theme.TEXT, this::clipToPlayhead),
                editTool(Icons.FORWARD, "بعد 0.1ث", Theme.TEXT, () -> nudgeClip(SR / 10)),
                editTool(Icons.REWIND, "قبل 0.1ث", Theme.TEXT, () -> nudgeClip(-SR / 10)));
    }

    private View buildRangeBar() {
        return scrollBar(
                tool(Icons.CLOSE, "إلغاء", Theme.TEXT2, () -> { timeline.clearRange(); updateUi(); }),
                tool(Icons.PLAY, "تشغيل", Theme.ACCENT2, this::playSelection),
                editTool(Icons.RECORD, "سجّل هنا", Theme.RED, this::punchChoice),
                editTool(Icons.RIPPLE, "حذف وسحب", Theme.RED, this::rippleDelete),
                tool(Icons.WAND, "أدوات", Theme.TEXT, this::toolsSheet),
                editTool(Icons.SPLIT, "قص", Theme.TEXT, this::cutSelection),
                tool(Icons.DUPLICATE, "نسخ", Theme.TEXT, this::copySelection),
                editTool(Icons.SILENCE, "كتم", Theme.TEXT, this::silenceRange),
                editTool(Icons.JOIN, "دمج", Theme.TEXT, this::joinPieces));
    }

    private View scrollBar(View... tools) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Theme.dp(this, 4), Theme.dp(this, 7), Theme.dp(this, 4), Theme.dp(this, 5));
        for (View v : tools) row.addView(v);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setFillViewport(true);
        hs.addView(row);
        return hs;
    }

    private void showBar(View bar) {
        if (bar == shownBar) return;
        shownBar.animate().cancel();
        shownBar.setVisibility(View.GONE);
        shownBar = bar;
        if (bar instanceof HorizontalScrollView) bar.post(() -> ((HorizontalScrollView) bar).fullScroll(View.FOCUS_RIGHT));
        bar.setVisibility(View.VISIBLE);
        bar.setAlpha(0f);
        bar.setTranslationY(Theme.dpf(this, 10));
        bar.animate().alpha(1f).translationY(0).setDuration(150);
    }

    private View buildSnack() {
        LinearLayout s = new LinearLayout(this);
        s.setOrientation(LinearLayout.HORIZONTAL);
        s.setGravity(Gravity.CENTER_VERTICAL);
        s.setPaddingRelative(Theme.dp(this, 16), Theme.dp(this, 6), Theme.dp(this, 6), Theme.dp(this, 6));
        s.setBackground(Theme.outlined(0xFA2A2A38, Theme.STROKE, Theme.dpf(this, 16), Theme.dp(this, 1)));
        snackText = Theme.text(this, "", 13.5f, Theme.TEXT, false);
        s.addView(snackText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView u = Theme.text(this, "تراجع ↶", 14, Theme.ACCENT2, true);
        u.setPadding(Theme.dp(this, 14), Theme.dp(this, 10), Theme.dp(this, 14), Theme.dp(this, 10));
        u.setBackground(Theme.pressable(Theme.rounded(0, 0), Theme.dpf(this, 12)));
        u.setOnClickListener(v -> undo());
        s.addView(u);
        s.setVisibility(View.GONE);
        return s;
    }

    private final Runnable snackOff = this::hideSnack;

    /** Say what just changed, with undo right next to it. Goes away by itself or with the next edit. */
    private void snack(String msg) {
        snack.removeCallbacks(snackOff);
        snackText.setText(msg);
        snack.animate().cancel();
        snack.setVisibility(View.VISIBLE);
        snack.setAlpha(0f);
        snack.setTranslationY(Theme.dpf(this, 16));
        snack.animate().alpha(1f).translationY(0).setDuration(160);
        snack.postDelayed(snackOff, 5000);
    }

    private void hideSnack() {
        if (snack == null) return;
        snack.removeCallbacks(snackOff);
        snack.animate().cancel();
        snack.setVisibility(View.GONE);
    }

    /**
     * Move the selected clip a little earlier or later. It stops at the clip next to it instead
     * of covering it. Quick taps in a row count as one step for undo.
     */
    private void nudgeClip(long by) {
        Clip c = timeline.selectedClip();
        Track t = selTrack();
        if (c == null || t == null) return;
        long lo = 0, hi = Long.MAX_VALUE;
        for (Clip k : t.clips) {
            if (k == c) continue;
            if (k.end() <= c.start) lo = Math.max(lo, k.end());
            else if (k.start >= c.end()) hi = Math.min(hi, k.start);
        }
        long ns = Math.max(lo, Math.min(hi - c.length, c.start + by));
        if (ns == c.start) { Dialogs.toast(this, by < 0 ? "لاصق في اللي قبله" : "لاصق في اللي بعده"); return; }
        long now = System.currentTimeMillis();
        if (!c.id.equals(lastNudgeClip) || now - lastNudge > 1500) history.save(project);
        lastNudge = now;
        lastNudgeClip = c.id;
        c.start = ns;
        t.sort();
        afterEdit(true);
        timeline.invalidate();
    }

    /** Make the selected clip start exactly at the playhead. */
    private void clipToPlayhead() {
        Clip c = timeline.selectedClip();
        Track t = selTrack();
        if (c == null || t == null) return;
        long pos = engine.position();
        if (pos == c.start) return;
        boolean covers = false;
        for (Clip k : t.clips) if (k != c && k.start < pos + c.length && k.end() > pos) covers = true;
        history.save(project);
        t.clips.remove(c);
        Clip moved = c.copy();
        moved.start = pos;
        Edits.insertOverwrite(t, moved);
        timeline.selectedClipId = moved.id;
        afterEdit(true);
        timeline.invalidate();
        if (covers) snack("غطّى على جزء من مقطع ثاني");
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
        for (View v : editButtons) v.setEnabled(idle);
        splitBtn.setEnabled(idle);
        boolean canPaste = session.clipboard != null && !session.clipboard.isEmpty();
        boolean beat = firstLoopTrack() != null;
        Track st0 = timeline.selectedTrackOrNull();
        boolean pieces = st0 != null && !st0.loop && st0.clips.size() > 1;
        pasteBtn.setVisibility(canPaste ? View.VISIBLE : View.GONE);
        pasteBtn.setEnabled(idle);
        beatBtn.setVisibility(beat ? View.VISIBLE : View.GONE);
        joinBtn.setVisibility(beat && !pieces ? View.GONE : View.VISIBLE);
        joinBtn.setEnabled(idle && pieces);
        clipJoinBtn.setEnabled(idle && pieces);
        takesBtn.setVisibility(clip != null && !clip.validAlts().isEmpty() ? View.VISIBLE : View.GONE);
        showBar(st == AudioEngine.State.RECORDING ? mainBar : range ? rangeBar : clip != null ? clipBar : mainBar);
        selectBtn.color(timeline.selectMode ? Theme.ACCENT2 : Theme.TEXT).background(timeline.selectMode ? Theme.alpha(Theme.ACCENT2, 0.16f) : 0);
        timeText.setTextColor(st == AudioEngine.State.RECORDING ? Theme.RED : Theme.TEXT);
        showTime(engine.position());
        updateMicChip();
        boolean rec = st == AudioEngine.State.RECORDING;
        boolean about = !rec && (range || timeline.selectMode || clip != null);
        meter.setVisibility(rec ? View.VISIBLE : View.INVISIBLE);
        hint.setVisibility(about ? View.VISIBLE : View.INVISIBLE);
        micChip.setVisibility(about ? View.INVISIBLE : View.VISIBLE);
        if (rec && engine.isPunching()) {
            shownPass = -1;
            showPunchHint();
            hint.setVisibility(View.VISIBLE);
            micChip.setVisibility(View.INVISIBLE);
        }
        tenthText.setTextColor(rec ? Theme.RED : Theme.TEXT3);
        if (st != AudioEngine.State.RECORDING) meter.reset();
        if (range) {
            hint.setText("محدد " + Theme.time(timeline.selB - timeline.selA, SR, true) + " — وش تبي تسوي فيه؟");
        } else if (timeline.selectMode) {
            hint.setText("اسحب على المسار وحدد الجزء");
        } else if (clip != null) {
            hint.setText("يبدأ " + Theme.time(clip.start, SR, true) + "  •  مطوّل لتحريكه، وأطرافه لقصّه");
        }
        timeline.projectChanged();
    }

    private void hideCountdown() { if (countdown != null) countdown.setVisibility(View.GONE); }

    private final Choreographer.FrameCallback tick = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long t) {
            if (engine == null || !engine.isBusy()) { ticking = false; hideCountdown(); updateUi(); return; }
            long pos = engine.position();
            showTime(pos);
            if (playUntil >= 0 && engine.state() == AudioEngine.State.PLAYING && pos >= playUntil) {
                playUntil = -1;
                engine.stop();
            }
            long pre = engine.prerollRemaining();
            if (pre > 0) {
                countdown.setVisibility(View.VISIBLE);
                countdown.setText(String.valueOf((pre + SR - 1) / SR));
            } else if (countdown.getVisibility() == View.VISIBLE) countdown.setVisibility(View.GONE);
            if (engine.isPunching()) showPunchHint();
            timeline.invalidate();
            if ((t / 500_000_000L) != lastChipTick) { lastChipTick = t / 500_000_000L; updateMicChip(); }
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private long lastChipTick;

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
        pos = Math.max(0, Math.min(pos, timeline.lastPos()));
        AudioEngine.State st = engine.state();
        if (st == AudioEngine.State.RECORDING) return;
        if (st == AudioEngine.State.PLAYING) {
            engine.stop();
            engine.seek(pos);
            engine.play();
        } else {
            engine.seek(pos);
        }
        updateUi();
    }

    @Override public void onSelectionChanged() { updateUi(); }

    @Override
    public void onScrub(long pos) {
        if (engine.state() == AudioEngine.State.RECORDING) return;
        if (engine.state() == AudioEngine.State.PLAYING) { engine.stop(); resumeAfterScrub = true; }
        engine.seek(Math.max(0, pos));
        showTime(engine.position());
        timeline.invalidate();
    }

    @Override
    public void onScrubEnd() {
        if (resumeAfterScrub) { resumeAfterScrub = false; engine.play(); startTicking(); }
        updateUi();
    }

    @Override public void beforeEdit() { history.save(project); }

    @Override
    public void afterEdit(boolean structural) {
        hideSnack();
        engine.projectChanged(project);
        // The sound may have become shorter: do not leave the playhead after its end.
        if (!engine.isBusy() && engine.position() > timeline.lastPos()) engine.seek(timeline.lastPos());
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
            Dialogs.dock(this, "صوت «" + t.name + "»", null, s.view, null, "تم", () -> { history.save(project); t.gainDb = s.get(); afterEdit(true); }, null, null);
        }));
        if (t.loop && !t.click || t.beatSrc != null)
            items.add(new Dialogs.Item(Icons.FORWARD, Theme.ACCENT2, "سرعة ونغمة الإيقاع",
                    t.bpm > 0 ? Math.round(t.bpm * t.tempo) + " BPM" : null, () -> beatPanel(t)));
        if (t.click) items.add(new Dialogs.Item(Icons.LEVEL, Theme.AMBER, "إعدادات المترونوم", null, this::metronomeDialog));
        items.add(new Dialogs.Item(Icons.REDO, t.loop ? Theme.GREEN : Theme.TEXT2,
                t.loop ? "التكرار: شغّال" : "خلّه يتكرر", "المسار يعيد نفسه لين توقف", () -> {
                    history.save(project);
                    t.loop = !t.loop;
                    afterEdit(true);
                }));
        if (project.tracks.size() > 1)
            items.add(new Dialogs.Item(Icons.VOICE, t.solo ? Theme.GREEN : Theme.TEXT2, t.solo ? "انفراد: شغّال" : "انفراد",
                    "تسمع هالمسار لحاله", () -> { t.solo = !t.solo; afterEdit(false); }));
        items.add(new Dialogs.Item(Icons.FADE, t.duck ? Theme.GREEN : Theme.TEXT2,
                t.duck ? "الخفض التلقائي: شغّال" : "خفض تلقائي وقت الكلام",
                "للموسيقى: تنخفض لحالها لما تتكلم", () -> { history.save(project); t.duck = !t.duck; afterEdit(true);
                    Dialogs.toast(this, t.duck ? "«" + t.name + "» بتنخفض وقت الكلام" : "طفيت الخفض التلقائي"); }));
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

    @Override
    public void onMarkerTap(Marker m) {
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.PLAY, Theme.ACCENT2, "روح لها", Theme.time(m.pos, SR, true), () -> onSeek(m.pos)));
        items.add(new Dialogs.Item(Icons.TRACK, Theme.AMBER, "إعادة تسمية", null, () ->
                Dialogs.input(this, "اسم العلامة", m.label, n -> { history.save(project); m.label = n; afterEdit(true); })));
        items.add(new Dialogs.Item(Icons.DELETE, Theme.RED, "حذف العلامة", null, () -> {
            history.save(project);
            project.markers.remove(m);
            afterEdit(true);
        }));
        Dialogs.sheet(this, m.label == null || m.label.isEmpty() ? "علامة" : m.label, items);
    }

    private void toggleSelectMode() {
        timeline.selectMode = !timeline.selectMode;
        if (timeline.selectMode) Dialogs.toast(this, "اسحب على المسار وحدد الجزء");
        updateUi();
    }

    private void playSelection() {
        if (!timeline.hasRange()) return;
        if (engine.isBusy()) engine.stop();
        engine.seek(timeline.selA);
        playUntil = timeline.selB;
        engine.play();
        startTicking();
        updateUi();
    }

    private void copySelection() {
        Track t = selTrack();
        if (t == null || !timeline.hasRange()) return;
        session.clipboard = Edits.copyRange(t, timeline.selA, timeline.selB);
        if (session.clipboard.isEmpty()) { session.clipboard = null; Dialogs.toast(this, "الجزء المحدد فاضي"); return; }
        Dialogs.toast(this, "تم النسخ ✓ حط المؤشر وين تبي، واختر المسار، واضغط «لصق»");
        updateUi();
    }

    private void cutSelection() {
        Track t = selTrack();
        if (t == null || !timeline.hasRange()) return;
        List<Clip> c = Edits.copyRange(t, timeline.selA, timeline.selB);
        if (c.isEmpty()) { Dialogs.toast(this, "الجزء المحدد فاضي"); return; }
        session.clipboard = c;
        history.save(project);
        Edits.carve(t, timeline.selA, timeline.selB);
        timeline.clearRange();
        afterEdit(true);
        snack("تم القص ✓ اضغط «لصق» وين ما تبي");
    }

    private void paste() {
        Track t = selTrack();
        if (t == null || session.clipboard == null || session.clipboard.isEmpty()) return;
        long pos = engine.position();
        history.save(project);
        List<Clip> placed = Edits.paste(t, session.clipboard, pos);
        timeline.clearRange();
        timeline.selectedClipId = placed.size() == 1 ? placed.get(0).id : null;
        afterEdit(true);
        long len = 0;
        for (Clip c : session.clipboard) len = Math.max(len, c.end());
        timeline.selA = pos;
        timeline.selB = pos + len;
        timeline.selectedClipId = null;
        updateUi();
        Dialogs.toast(this, "تم اللصق في «" + t.name + "». الجزء محدد، تقدر تحط عليه صدى من «أدوات»");
    }

    private void addMarker() {
        long pos = engine.position();
        history.save(project);
        Marker m = new Marker();
        m.id = Ids.next();
        m.pos = pos;
        m.label = "علامة " + (project.markers.size() + 1);
        project.markers.add(m);
        project.sortMarkers();
        afterEdit(true);
        Dialogs.toast(this, "حطيت علامة عند " + Theme.time(pos, SR, true) + " (اضغطها في المسطرة)");
    }

    /** All tracks' volume, mute, solo and ducking in one place. Changes are heard live. */
    private void mixerPanel() {
        final String before;
        try { before = project.editState().toString(); } catch (Exception e) { return; }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < project.tracks.size(); i++) {
            Track t = project.tracks.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            int pd = Theme.dp(this, 12);
            card.setPadding(pd, Theme.dp(this, 8), pd, Theme.dp(this, 8));
            card.setBackground(Theme.rounded(Theme.SURFACE2, Theme.dpf(this, 14)));
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            View dot = new View(this);
            dot.setBackground(Theme.rounded(Theme.trackColor(project, i), Theme.dpf(this, 5)));
            head.addView(dot, new LinearLayout.LayoutParams(Theme.dp(this, 10), Theme.dp(this, 10)));
            TextView name = Theme.text(this, t.name, 15, Theme.TEXT, true);
            name.setPadding(0, 0, Theme.dp(this, 8), 0);
            head.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(toggle("M", t.mute, Theme.AMBER, v -> { t.mute = v; engine.projectChanged(project); timeline.invalidate(); }));
            head.addView(toggle("S", t.solo, Theme.GREEN, v -> { t.solo = v; engine.projectChanged(project); timeline.invalidate(); }));
            head.addView(toggle("خفض", t.duck, Theme.ACCENT2, v -> { t.duck = v; engine.projectChanged(project); }));
            card.addView(head);
            Dialogs.Slider vol = new Dialogs.Slider(this, "الصوت", -30, 12, 84, t.gainDb, EditorActivity::fmtDb);
            vol.onChange(() -> { t.gainDb = vol.get(); engine.projectChanged(project); });
            card.addView(vol.view);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Theme.dp(this, 8);
            box.addView(card, lp);
        }
        box.addView(Dialogs.note(this, "\u200F«M» كتم، «S» انفراد، و«خفض» يخلي المسار ينخفض لحاله وقت ما تتكلم (للموسيقى). اضغط ▶ وأنت تعدّل عشان تسمع التغيير."));
        Dialog d = Dialogs.dock(this, "الميكسر", null, box, null, "تم", null, null, null);
        d.setOnDismissListener(x -> {
            try {
                String after = project.editState().toString();
                if (!after.equals(before)) {
                    history.pushState(before);
                    afterEdit(true);
                }
            } catch (Exception ignored) { }
        });
    }

    private TextView toggle(String label, boolean on, int color, java.util.function.Consumer<Boolean> change) {
        TextView b = Theme.text(this, label, 12.5f, on ? Theme.BG : Theme.TEXT2, true);
        b.setGravity(Gravity.CENTER);
        int ph = Theme.dp(this, 10), pv = Theme.dp(this, 5);
        b.setPadding(ph, pv, ph, pv);
        final boolean[] state = {on};
        Runnable style = () -> {
            b.setBackground(state[0] ? Theme.rounded(color, Theme.dpf(this, 10)) : Theme.outlined(Theme.SURFACE, Theme.STROKE, Theme.dpf(this, 10), 1));
            b.setTextColor(state[0] ? Theme.BG : Theme.TEXT2);
        };
        style.run();
        b.setOnClickListener(v -> { state[0] = !state[0]; style.run(); change.accept(state[0]); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(Theme.dp(this, 6));
        b.setLayoutParams(lp);
        return b;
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

    /** Hear yourself only with wired headphones: on the speaker it would howl, Bluetooth comes too late. */
    private boolean monitorAllowed(boolean tell) {
        if (!prefs.monitor()) return false;
        String hp = headphones();
        if ("wired".equals(hp)) return true;
        if (tell) Dialogs.toast(this, hp == null ? "وصّل سماعة سلكية عشان تسمع صوتك وأنت تسجّل"
                : "سماع صوتك يشتغل مع السماعة السلكية بس، البلوتوث يتأخر ويلخبطك");
        return false;
    }

    private void showPunchHint() {
        int pass = engine.livePass();
        if (pass == shownPass) return;
        shownPass = pass;
        hint.setText(pass > 0 ? "يدور على الجزء  •  المحاولة " + pass : "يسجّل على الجزء المحدد ويوقف لحاله");
    }

    /** What you hear in the headphones while recording. Changes work during the take too. */
    private void headphonesPanel() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        String hp = headphones();
        TextView status = Theme.text(this, hp == null ? "ما فيه سماعة موصّلة" : "wired".equals(hp) ? "موصّلة: سماعة سلكية ✓" : "موصّلة: سماعة بلوتوث",
                14, hp == null ? Theme.TEXT3 : Theme.GREEN, true);
        status.setPadding(0, 0, 0, Theme.dp(this, 8));
        box.addView(status);
        Switch mon = styledSwitch("اسمع صوتك بالسماعة وأنت تسجّل", prefs.monitor());
        Dialogs.Slider monLvl = new Dialogs.Slider(this, "صوتك بالسماعة", -24, 6, 60, prefs.monitorDb(), EditorActivity::fmtDb);
        Dialogs.Slider cue = new Dialogs.Slider(this, "الإيقاع والمسارات بالسماعة", -24, 6, 60, prefs.cueDb(), EditorActivity::fmtDb);
        mon.setOnCheckedChangeListener((b, on) -> {
            prefs.monitor(on);
            if (engine.state() == AudioEngine.State.RECORDING) engine.setMonitorLive(on && monitorAllowed(true));
            else if (on) monitorAllowed(true);
        });
        monLvl.onChange(() -> { prefs.monitorDb(monLvl.get()); engine.setMonitorGain(monLvl.get()); });
        cue.onChange(() -> { prefs.cueDb(cue.get()); engine.setCueGain(cue.get()); });
        box.addView(mon);
        box.addView(monLvl.view);
        box.addView(cue.view);
        box.addView(Dialogs.note(this, "سماع صوتك يشتغل مع السماعة السلكية بس. فيه تأخير بسيط يختلف من جوال لجوال، ولو حسيته يلخبطك طفّه."));
        box.addView(Dialogs.note(this, "هذي المستويات لأذنك بس: ما تغيّر التسجيل ولا التصدير، وتقدر تعدلها وأنت تسجّل."));
        box.addView(Dialogs.note(this, "عشان صوتك يركب على الإيقاع: الإعدادات ← «معايرة تلقائية»."));
        Dialogs.panel(this, "السماعة", box, "تم", null, null, null);
    }

    /** Record on the selected part: once, or round and round for several takes. */
    private void punchChoice() {
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.RECORD, Theme.RED, "سجّل الجزء مرة وحدة", "يشغّل اللي قبله ثانيتين، ويوقف لحاله في آخره", () -> {
            punchLoopNext = false;
            toggleRecord();
        }));
        items.add(new Dialogs.Item(Icons.TAKES, Theme.ACCENT2, "كرر الجزء وسجّل كذا محاولة", "يدور على الجزء لين توقف، وبعدها تختار أحسن محاولة", () -> {
            punchLoopNext = true;
            toggleRecord();
        }));
        Dialogs.sheet(this, "التسجيل على الجزء المحدد", items);
    }

    /** The takes of a part: listen to each in place and keep the best. */
    private void takesPanel() {
        Clip sel = timeline.selectedClip();
        if (sel == null || sel.validAlts().isEmpty()) return;
        final String clipId = sel.id;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final Dialog[] d = new Dialog[1];
        final Runnable[] build = new Runnable[1];
        build[0] = () -> {
            box.removeAllViews();
            Clip c = clipById(clipId);
            if (c == null) { if (d[0] != null) d[0].dismiss(); return; }
            box.addView(Dialogs.note(this, "اضغط على أي محاولة تسمعها مكانها. اللي عليها ✓ هي اللي بتبقى."));
            List<Clip.Alt> alts = c.validAlts();
            List<Object> all = new ArrayList<>();
            all.add(c);
            all.addAll(alts);
            all.sort((x, y) -> Integer.compare(x instanceof Clip ? ((Clip) x).takeNo : ((Clip.Alt) x).no,
                    y instanceof Clip ? ((Clip) y).takeNo : ((Clip.Alt) y).no));
            for (Object o : all) {
                boolean cur = o instanceof Clip;
                int no = cur ? ((Clip) o).takeNo : ((Clip.Alt) o).no;
                String label = (no > 0 ? "المحاولة " + no : "محاولة") + (cur ? "  ✓" : "");
                TextView b = Dialogs.button(this, label, cur, () -> {
                    Clip now = clipById(clipId);
                    if (now == null) return;
                    if (!cur) {
                        history.save(project);
                        Clip live = clipById(clipId);
                        Clip.Alt pick = null;
                        for (Clip.Alt a : live.validAlts()) if (a.no == ((Clip.Alt) o).no && a.src.equals(((Clip.Alt) o).src)) pick = a;
                        if (pick != null) live.useAlt(pick);
                        afterEdit(true);
                        now = live;
                    }
                    playPart(now.start, now.end());
                    build[0].run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = Theme.dp(this, 6);
                box.addView(b, lp);
            }
            TextView drop = Dialogs.button(this, "احذف باقي المحاولات", false, () ->
                    Dialogs.confirm(this, "حذف باقي المحاولات؟", "تبقى المحاولة اللي عليها ✓ بس. (تقدر ترجعها بالتراجع ↶)", "حذف", () -> {
                        Clip live = clipById(clipId);
                        if (live == null) return;
                        history.save(project);
                        live.alts = null;
                        afterEdit(true);
                        if (d[0] != null) d[0].dismiss();
                    }));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Theme.dp(this, 16);
            box.addView(drop, lp);
        };
        build[0].run();
        d[0] = Dialogs.panel(this, "المحاولات", box, "تم", null, null, null);
        d[0].setOnDismissListener(x -> { if (engine.state() == AudioEngine.State.PLAYING) engine.stop(); updateUi(); });
    }

    private Clip clipById(String id) {
        for (Track t : project.tracks) for (Clip c : t.clips) if (c.id.equals(id)) return c;
        return null;
    }

    /** Play a part with a second before it, and stop a moment after it. */
    private void playPart(long from, long to) {
        if (engine.isBusy()) engine.stop();
        engine.seek(Math.max(0, from - SR));
        playUntil = to + SR / 2;
        engine.play();
        startTicking();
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

    /** Headphones connected (wired, USB or Bluetooth)? Returns null when none, else a name. */
    private String headphones() {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return null;
        String bt = null;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (d.getType()) {
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                case AudioDeviceInfo.TYPE_USB_DEVICE:
                    return "wired";
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                    bt = "bt";
                    break;
                default:
                    if (Build.VERSION.SDK_INT >= 31 && d.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET) bt = "bt";
            }
        }
        return bt;
    }

    private boolean recordWithoutBeat;
    private boolean btHinted;

    private void startRecording() {
        if (engine.state() == AudioEngine.State.PLAYING) engine.stop();
        // Effects have their own tracks: record on the voice track instead.
        Track pick = timeline.selectedTrackOrNull();
        if (pick != null && (pick.sfx || pick.click)) {
            int to = voiceTrack();
            if (to < 0) { project.addTrack(project.nextTrackName()); to = project.tracks.size() - 1; }
            timeline.selectedTrack = to;
            timeline.selectedClipId = null;
            Dialogs.toast(this, "التسجيل بينزل على «" + project.tracks.get(to).name + "»");
        }
        // Recording over other tracks needs headphones, or the speaker gets recorded too.
        boolean wantsOthers = project.beatMode || prefs.playOthers();
        boolean othersAudio = false;
        Track tgt = timeline.selectedTrackOrNull();
        for (Track o : project.tracks) if (o != tgt && !o.clips.isEmpty() && project.audible(o)) othersAudio = true;
        if (wantsOthers && othersAudio && !recordWithoutBeat) {
            String hp = headphones();
            if (hp == null) {
                TextView t = Theme.text(this, "عشان الإيقاع ما يدخل المايك وينسجل مرتين، لازم تسمعه من سماعة (سلكية أو بلوتوث).\n\nوصّل السماعة وارجع اضغط تسجيل.", 15, Theme.TEXT2, false);
                t.setLineSpacing(0, 1.25f);
                Dialogs.panel(this, "🎧 وصّل السماعة", t, "تمام", null, "سجّل بدون الإيقاع", () -> {
                    recordWithoutBeat = true;
                    startRecording();
                    recordWithoutBeat = false;
                });
                return;
            }
            if ("bt".equals(hp) && !btHinted) {
                btHinted = true;
                Dialogs.toast(this, "سماعة البلوتوث فيها تأخير. سوّ «معايرة التزامن» وهي شغّالة عشان التسجيل يركب على الإيقاع");
            }
        }
        Track target = timeline.selectedTrackOrNull();
        if (target == null) {
            if (project.tracks.isEmpty()) project.addTrack("مسار 1");
            target = project.tracks.get(0);
            timeline.selectedTrack = 0;
        }
        // A part is selected: record only that part (punch in), maybe round and round.
        long pA = -1, pB = -1;
        boolean loopPart = punchLoopNext;
        punchLoopNext = false;
        if (timeline.hasRange() && !target.loop && !target.sfx && !target.click && timeline.selB - timeline.selA >= SR / 2) {
            pA = timeline.selA;
            pB = timeline.selB;
        } else loopPart = false;
        timeline.selectedClipId = null;
        if (pA < 0) timeline.clearRange();
        long at = engine.position();
        boolean withOthers = (project.beatMode || prefs.playOthers()) && !recordWithoutBeat;
        boolean othersHaveAudio = false;
        for (Track o : project.tracks) if (o != target && !o.clips.isEmpty() && project.audible(o)) othersHaveAudio = true;
        withOthers = withOthers && othersHaveAudio;
        int preroll = prefs.countdown(project.beatMode) * SR;
        if (pA >= 0) preroll = Math.max(preroll, 2 * SR);   // hear what comes before the part
        if ((withOthers || pA >= 0) && !prefs.latencyMeasured() && !latencyHinted) {
            latencyHinted = true;
            Dialogs.toast(this, "نصيحة: سوّ «معايرة التزامن» من الإعدادات عشان صوتك يركب على الإيقاع بالضبط");
        }
        AudioEngine.RecordOptions opt = new AudioEngine.RecordOptions();
        opt.playOthers = withOthers;
        opt.preroll = preroll;
        opt.monitor = monitorAllowed(true);
        if (pA >= 0) {
            opt.punchFrom = pA;
            opt.punchTo = pB;
            opt.loop = loopPart;
            // Keep recording a moment after the part, so the delay of the phone is covered.
            opt.tail = (int) Math.round(prefs.latencyMs() * SR / 1000.0) + SR / 4;
        }
        engine.setMonitorGain(prefs.monitorDb());
        engine.setCueGain(prefs.cueDb());
        boolean ok = engine.record(target, at, prefs.audioSource(), findInputDevice(), opt);
        if (ok && pA >= 0 && loopPart) Dialogs.toast(this, "يدور على الجزء: سجّل كذا مرة، واضغط إيقاف لما تخلص");
        if (ok) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            RecordService.start(this);
            startTicking();
        }
        updateUi();
    }

    /**
     * The mic to record from. A mic chosen in the settings wins. In automatic mode an external
     * USB mic (like a DJI receiver) is used, otherwise always the phone's own mic, even when
     * headphones with a mic are plugged in (you listen in the headphones, the phone records).
     */
    private AudioDeviceInfo findInputDevice() {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return null;
        AudioDeviceInfo[] all = am.getDevices(AudioManager.GET_DEVICES_INPUTS);
        int id = prefs.inputDevice();
        if (id != 0) {
            for (AudioDeviceInfo d : all) if (d.getId() == id) return d;
        }
        AudioDeviceInfo builtin = null;
        for (AudioDeviceInfo d : all) {
            if (d.getType() == AudioDeviceInfo.TYPE_USB_DEVICE || d.getType() == AudioDeviceInfo.TYPE_USB_ACCESSORY) return d;
            if (builtin == null && d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) builtin = d;
        }
        return builtin;
    }

    /** Put a finished take on its track. */
    private void commitTake(AudioEngine.Take take) {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        RecordService.stop(this);
        session.commit(take);
    }

    /** After a take was placed (from the screen, the notification, or a mic error). */
    private void afterTake() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        RecordService.stop(this);
        if (session.lastPunchTakes > 0) {
            timeline.clearRange();
            if (session.lastPunchClipId != null) timeline.selectedClipId = session.lastPunchClipId;
        }
        updateUi();
        if (session.lastPunchTakes > 1) snack("سجّلت " + session.lastPunchTakes + " محاولات. اضغط «المحاولات» واختر أحسنها");
        else if (session.lastPunchTakes == 1) snack("سجّلت على الجزء المحدد بس، والباقي ما تغيّر");
        else if (session.lastCommitRemovedAfter) snack("سجّلت فوق الكلام القديم وانشال اللي بعده");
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
            snack("انحذف الجزء");
            return;
        }
        Clip c = timeline.selectedClip();
        if (c == null) { Dialogs.toast(this, "اختر مقطع أو حدد جزء"); return; }
        history.save(project);
        t.clips.remove(c);
        timeline.selectedClipId = null;
        afterEdit(true);
        snack("انحذف المقطع");
    }

    /**
     * In a video project, anything that makes the sound shorter or longer moves it away from the
     * picture. Ask first, and offer muting (which keeps the timing) where it makes sense.
     */
    private void videoGuard(String what, Runnable mute, Runnable go) {
        if (!project.isVideo()) { go.run(); return; }
        TextView t = Theme.text(this, what + " يغيّر طول الصوت، فالكلام ما عاد يطابق حركة الفيديو بعد هالمكان."
                + (mute != null ? "\n\nلو تبي تشيل الجزء وتبقى المطابقة، اختر «كتم الجزء»." : ""), 15, Theme.TEXT2, false);
        t.setLineSpacing(0, 1.25f);
        final android.app.Dialog[] d = new android.app.Dialog[1];
        d[0] = Dialogs.panel(this, "🎬 انتبه: هذا مشروع فيديو", t,
                mute != null ? "كتم الجزء" : "إلغاء", mute,
                "كمّل عادي", () -> { d[0].dismiss(); go.run(); });
    }

    private void rippleDelete() {
        if (!timeline.hasRange()) { Dialogs.toast(this, "حدد جزء أول: اضغط مطوّلًا على المسار واسحب"); return; }
        videoGuard("«حذف وسحب»", this::silenceRange, this::rippleDeleteNow);
    }

    private void rippleDeleteNow() {
        if (!timeline.hasRange()) return;
        history.save(project);
        long a = timeline.selA, b = timeline.selB;
        Edits.rippleDelete(project, a, b);
        timeline.clearRange();
        timeline.selectedClipId = null;
        afterEdit(true);
        onSeek(a);
        snack("انحذف الجزء (" + fmtSec((b - a) / (float) SR) + ") وتقرّب الباقي");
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
        Dialogs.dock(this, "التلاشي", null, box, null, "تطبيق", () -> {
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
        Dialogs.dock(this, onClip ? "مستوى الصوت" : t.name, null, box, null, "تطبيق", () -> {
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
        if (engine.isBusy() && engine.state() != AudioEngine.State.RECORDING) engine.stop();
        if (engine.state() == AudioEngine.State.RECORDING) { Dialogs.toast(this, "أوقف التسجيل أول"); return; }
        List<Dialogs.Item> clean = new ArrayList<>(), better = new ArrayList<>(), change = new ArrayList<>(), music = new ArrayList<>();
        clean.add(new Dialogs.Item(Icons.WAND, Theme.ACCENT2, "سلسلة القناة ⚡", "كل أدواتك المفضلة بضغطة وحدة", fx(this::chainDialog, false)));
        clean.add(new Dialogs.Item(Icons.SILENCE, Theme.ACCENT2, "إزالة الصمت", "تشوف الفراغات قبل القص وتختار وش ينشال", () -> videoGuard("«إزالة الصمت»", null, fx(this::silenceDialog, false))));
        clean.add(new Dialogs.Item(Icons.GATE, Theme.ACCENT2, "إزالة الضوضاء بعينة", "تحدد مكان الضجة (مكيف، مروحة) وتنشال من التسجيل كله", this::noisePrintDialog));
        clean.add(new Dialogs.Item(Icons.WAND, Theme.ACCENT2, "إزالة الضوضاء بالذكاء الاصطناعي", "تلقائي، للضجة المتغيرة (شارع، ناس)", fx(this::denoiseDialog, false)));
        clean.add(new Dialogs.Item(Icons.VOICE, Theme.ACCENT2, "إزالة صدى الغرفة", "يخفف الرنّة والصدى", fx(this::dereverbDialog, false)));
        clean.add(new Dialogs.Item(Icons.FADE, Theme.ACCENT2, "مزيل الصفير (De-esser)", "يخفف حدّة السين والشين والصاد", fx(this::deEsserDialog, false)));
        clean.add(new Dialogs.Item(Icons.WAND, Theme.ACCENT2, "مزيل طقطقة الفم", "أصوات الريق والشفايف القصيرة", fx(this::deClickDialog, false)));
        clean.add(new Dialogs.Item(Icons.VOLUME, Theme.ACCENT2, "مزيل الطنين الكهربائي", "طنين الكهرباء والشواحن، يلقاه لحاله", fx(this::deHumDialog, false)));
        clean.add(new Dialogs.Item(Icons.GATE, Theme.ACCENT2, "بوابة الضوضاء", "تكتم الضجة الخفيفة بين الكلام", fx(this::gateDialog, false)));

        better.add(new Dialogs.Item(Icons.MIC, Theme.ACCENT2, "صوت إذاعي بضغطة", "فلتر + كمبرسر + وضوح، جاهز", fx(this::broadcastDialog, false)));
        better.add(new Dialogs.Item(Icons.VOICE, Theme.ACCENT2, "تخفيف الصوت الحلقي", "يريّح النبرة اللي طالعة من الحنجرة وينعّم الهمزة", fx(this::throatDialog, false)));
        better.add(new Dialogs.Item(Icons.LEVEL, Theme.ACCENT2, "توحيد مستوى الصوت (Normalize)", "يخلي صوتك بنفس مستوى يوتيوب أو البودكاست", fx(this::normalizeDialog, false)));
        better.add(new Dialogs.Item(Icons.VOLUME, Theme.ACCENT2, "كمبرسر (Compressor)", "يقرّب الصوت العالي من الواطي", fx(this::compressorDialog, false)));
        better.add(new Dialogs.Item(Icons.TRACK, Theme.ACCENT2, "إيكولايزر (EQ)", "باس، وسط، حدّة، وقص الطنين", fx(this::eqDialog, false)));

        change.add(new Dialogs.Item(Icons.VOICE, Theme.ACCENT2, "مغيّر الهوية", "صوت طبيعي بس ما يتعرّف عليك", fx(this::voiceDialog, false)));
        change.add(new Dialogs.Item(Icons.VOICE, Theme.ACCENT2, "صدى وريفيرب", "صدى، غرفة، قاعة", fx(this::spaceDialog, true)));
        change.add(new Dialogs.Item(Icons.FORWARD, Theme.ACCENT2, "التسريع والتبطيء", "أسرع أو أبطأ بنفس طبقة الصوت", () -> videoGuard("«التسريع والتبطيء»", null, fx(this::tempoDialog, true))));
        if (timeline.hasRange())
            change.add(new Dialogs.Item(Icons.SILENCE, Theme.ACCENT2, "كتم الجزء المحدد", "يحوّل الجزء المحدد لصمت", this::silenceRange));

        music.add(new Dialogs.Item(Icons.NOTE, Theme.ACCENT2, "أوتوتيون (Auto-Tune)", "يضبط نشاز الغناء على المقام، حتى البيات والرست", fx(this::tuneDialog, false)));
        music.add(new Dialogs.Item(Icons.LEVEL, Theme.ACCENT2, "مترونوم", "نقرات على السرعة اللي تبيها، ما تطلع في التصدير", this::metronomeDialog));
        Track lt = firstLoopTrack();
        if (lt != null)
            music.add(new Dialogs.Item(Icons.FORWARD, Theme.ACCENT2, "سرعة ونغمة الإيقاع", "غيّر الـ BPM والنغمة ويبقى يتكرر", () -> beatPanel(lt)));
        Dialogs.tabs(this, "الأدوات", new String[]{"تنظيف", "تحسين", "تغيير الصوت", "موسيقى"},
                java.util.Arrays.asList(clean, better, change, music), toolsTab, i -> toolsTab = i);
    }

    /** Things about the whole project. */
    private void moreSheet() {
        if (engine.state() == AudioEngine.State.RECORDING) { Dialogs.toast(this, "أوقف التسجيل أول"); return; }
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.IMPORT, Theme.ACCENT2, "استيراد ملفات صوت", "صوت أو فيديو، ملف أو أكثر", this::pickImport));
        items.add(new Dialogs.Item(Icons.LEVEL, Theme.ACCENT2, "الميكسر", "مستوى كل مسار، والكتم والخفض التلقائي", this::mixerPanel));
        items.add(new Dialogs.Item(Icons.VOLUME, Theme.ACCENT2, "مستوى المسار المحدد", null, this::gainDialog));
        items.add(new Dialogs.Item(Icons.PLUS, Theme.ACCENT2, "علامة عند المؤشر", "تعلّم مكان ترجع له بعدين", this::addMarker));
        items.add(new Dialogs.Item(Icons.TRACK, Theme.ACCENT2, "مسار جديد", null, this::onAddTrack));
        items.add(new Dialogs.Item(Icons.SETTINGS, Theme.ACCENT2, "الإعدادات", "المايك وطريقة التسجيل", this::settingsDialog));
        Dialogs.sheet(this, "المزيد", items);
    }

    // ---- joining pieces

    /**
     * Make one clip out of many, so everything after that works on all of it: the selected part
     * when there is one, otherwise the whole track.
     */
    private void joinPieces() {
        Track t = selTrack();
        if (t == null) return;
        long[] sp = timeline.hasRange() ? Edits.spanOf(t, timeline.selA, timeline.selB)
                : Edits.spanOf(t, 0, Long.MAX_VALUE);
        if (sp == null || Edits.countIn(t, sp[0], sp[1]) < 2) { Dialogs.toast(this, "الصوت قطعة وحدة أصلًا"); return; }
        long gaps = Edits.gapsIn(t, sp[0], sp[1]);
        if (gaps < SR / 20) { runJoin(t, sp, false); return; }
        final boolean[] close = {false};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Dialogs.note(this, "بين المقاطع فراغات مجموعها " + fmtSec(gaps / (float) SR) + ". وش أسوي فيها؟"));
        box.addView(Dialogs.chips(this, new String[]{"خلّها مثل ما هي", "شيلها وقرّب المقاطع"}, 0, i -> close[0] = i == 1));
        Dialogs.dock(this, "دمج المقاطع", null, box, null, "دمج", () -> {
            if (close[0]) videoGuard("إزالة الفراغات", null, () -> runJoin(t, sp, true));
            else runJoin(t, sp, false);
        }, null, null);
    }

    private void runJoin(Track t, long[] sp, boolean closeGaps) {
        final int count = Edits.countIn(t, sp[0], sp[1]);
        rework(t, "أدمج المقاطع…", (work, p) -> {
            long end = sp[1];
            if (closeGaps) end -= Edits.closeGaps(work, sp[0], sp[1]);
            return FxRunner.join(work, sp[0], end, sources, p).id;
        }, id -> {
            timeline.clearRange();
            timeline.selectedClipId = null;
        }, () -> "دمجت " + (count == 2 ? "مقطعين" : count <= 10 ? count + " مقاطع" : count + " مقطع") + " في قطعة وحدة ✓");
    }

    private interface TrackWork { String run(Track work, Progress p) throws Exception; }

    /** Change a copy of a track in the background, then put it in place as one undo step. */
    private void rework(Track t, String title, TrackWork job, java.util.function.Consumer<String> placed, Supplier<String> done) {
        if (engine.isBusy()) engine.stop();
        preview.stop();
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(this, title, () -> cancelled.set(true));
        final Track work = t.copy();
        worker.execute(() -> {
            String err = null, res = null;
            try {
                res = job.run(work, f -> { card.update(f); return !cancelled.get(); });
            } catch (Progress.Cancelled e) {
                err = "";
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String fe = err, fr = res;
            runOnUiThread(() -> {
                card.dismiss();
                if (fe != null) { if (!fe.isEmpty()) Dialogs.message(this, "ما زبطت", fe); return; }
                Track live = trackById(t.id);
                if (live == null || fr == null) { if (fe == null && done != null) Dialogs.toast(this, done.get()); return; }
                history.save(project);
                live.clips.clear();
                live.clips.addAll(work.clips);
                live.sort();
                placed.accept(fr);
                afterEdit(true);
                snack(done.get());
            });
        });
    }

    // ---- sound effects

    private void sfxSheet() {
        if (engine.state() == AudioEngine.State.RECORDING) { Dialogs.toast(this, "أوقف التسجيل أول"); return; }
        if (engine.isBusy()) engine.stop();
        new SfxSheet(this, sfx, preview, worker, sfxTab, new SfxSheet.Host() {
            @Override public void insert(SfxStore.Item item) { insertSfx(item); }

            @Override public void pickFiles() { pickAudio(REQ_SFX); }

            @Override public void tab(int index) { sfxTab = index; }
        });
    }

    /** Put an effect at the playhead, on an effects track that is free there. */
    private void insertSfx(SfxStore.Item item) {
        final long pos = engine.position();
        worker.execute(() -> {
            String src = null, err = null;
            try { src = sfx.copyInto(item, sources); } catch (Exception e) { err = e.getMessage() == null ? e.toString() : e.getMessage(); }
            final String fs = src, fe = err;
            runOnUiThread(() -> {
                if (fe != null) { Dialogs.message(this, "ما قدرت أضيف المؤثر", fe); return; }
                history.save(project);
                Clip c = new Clip();
                c.id = Ids.next();
                c.src = fs;
                c.start = pos;
                c.length = item.length;
                c.gainDb = item.gainDb;
                c.fadeIn = Edits.EDGE_FADE;
                c.fadeOut = Edits.EDGE_FADE;
                c.clampFades();
                Track t = Edits.sfxTrackFor(project, pos, c.length);
                t.clips.add(c);
                t.sort();
                timeline.clearRange();
                timeline.selectedTrack = project.tracks.indexOf(t);
                timeline.selectedClipId = c.id;
                afterEdit(true);
                timeline.ensureTrackVisible(timeline.selectedTrack);
                snack("انضاف «" + item.name + "» عند " + Theme.time(pos, SR, true));
            });
        });
    }

    private void addSfxFiles(List<Uri> uris) {
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(this, "أضيف المؤثرات…", () -> cancelled.set(true));
        worker.execute(() -> {
            String err = null;
            for (int i = 0; i < uris.size(); i++) {
                final int k = i;
                try {
                    sfx.add(this, uris.get(i), f -> { card.update((k + f) / uris.size()); return !cancelled.get(); });
                } catch (Progress.Cancelled e) {
                    break;
                } catch (Throwable e) {
                    err = e.getMessage() == null ? e.toString() : e.getMessage();
                }
            }
            final String fe = err;
            runOnUiThread(() -> {
                card.dismiss();
                sfxTab = SfxSheet.MINE;
                sfxSheet();
                if (fe != null) Dialogs.message(this, "ما قدرت أضيف كل الملفات", fe);
            });
        });
    }

    /** What an effect applies to. */
    private static final class Target {
        Track track;
        /** Copy of the track for background threads. */
        Track snapshot;
        long from, to;
        String label;
        boolean wholeClip;
        String clipId;
        /** WHOLE, CLIP or RANGE. */
        int scope;
        /** Where listening starts when the tool has its own waveform; null = at the playhead. */
        Supplier<Long> listenAt;
    }

    private static final int WHOLE = 0, CLIP = 1, RANGE = 2;
    /** What the open tool works on; -1 = the tool decides from the selection. */
    private int scope = -1;
    private boolean clipFirst;
    private Runnable openTool;
    private Dialog toolPanel;

    /**
     * Open a tool. Without a selected part it works on the whole track, even when a clip happens
     * to be selected (a tap on the timeline selects one), except tools marked clipFirst.
     */
    private Runnable fx(Runnable dialog, boolean preferClip) {
        return () -> {
            scope = -1;
            clipFirst = preferClip;
            openTool = dialog;
            toolPanel = null;
            dialog.run();
        };
    }

    /** Buttons to choose what the tool works on, when there is a choice. */
    private View scopeChips(Target g) {
        List<Integer> modes = new ArrayList<>();
        List<String> names = new ArrayList<>();
        modes.add(WHOLE);
        names.add("المسار كله");
        if (timeline.selectedClip() != null && g.track.clips.size() > 1) { modes.add(CLIP); names.add("المقطع المحدد"); }
        if (timeline.hasRange()) { modes.add(RANGE); names.add("الجزء المحدد"); }
        if (modes.size() < 2) return null;
        return Dialogs.chips(this, names.toArray(new String[0]), modes.indexOf(g.scope), i -> {
            if (modes.get(i) == g.scope || openTool == null) return;
            Dialog old = toolPanel;
            scope = modes.get(i);
            openTool.run(); // same tool again, measured on the new target
            if (old != null) old.dismiss();
        });
    }

    private Target target() {
        Track t = selTrack();
        if (t == null) return null;
        Target g = new Target();
        g.track = t;
        Clip c = timeline.selectedClip();
        int m = scope >= 0 ? scope : timeline.hasRange() ? RANGE : (clipFirst || t.sfx) && c != null ? CLIP : WHOLE;
        if (m == RANGE && !timeline.hasRange() || m == CLIP && c == null) m = WHOLE;
        g.scope = m;
        if (m == RANGE) {
            g.from = timeline.selA; g.to = timeline.selB; g.label = "على الجزء المحدد (" + Theme.time(g.to - g.from, SR, true) + ")";
        } else if (m == CLIP) {
            g.from = c.start; g.to = c.end(); g.label = "على المقطع المحدد (" + Theme.time(c.length, SR, true) + ")";
            g.wholeClip = true;
            g.clipId = c.id;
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

    /** First 30 seconds of the target, for automatic settings. */
    private float[] probe(Target g) {
        return FxRunner.render(g.snapshot, g.from, (int) Math.min(g.to - g.from, 30L * SR), sources);
    }

    private void silenceRange() {
        Track t = selTrack();
        if (t == null || !timeline.hasRange()) return;
        history.save(project);
        Edits.carve(t, timeline.selA, timeline.selB);
        afterEdit(true);
        snack("انكتم الجزء المحدد");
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

    private static int threads() { return Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)); }

    // ---- jobs: streaming effects and whole-chunk effects behind one interface

    private interface FxFactory { BlockFx create() throws Exception; }

    private interface OfflineFactory { OfflineFx create() throws Exception; }

    private interface Job {
        /** Output length / input length. */
        double ratio();
        /** Process the whole target and return the new source id. */
        String run(Target g, Progress p) throws Exception;
        /** in = audio starting `lead` samples before the target. Returns audio for the target only. */
        float[] preview(float[] in, int lead, long startSample) throws Exception;
    }

    private Job stream(FxFactory f) {
        return new Job() {
            @Override public double ratio() { return 1.0; }

            @Override public String run(Target g, Progress p) throws Exception {
                BlockFx fx = f.create();
                try {
                    return FxRunner.process(g.snapshot, g.from, g.to, FxRunner.defaultContext(), fx, sources, p);
                } finally {
                    if (fx instanceof AutoCloseable) try { ((AutoCloseable) fx).close(); } catch (Exception ignored) { }
                }
            }

            @Override public float[] preview(float[] in, int lead, long startSample) throws Exception {
                BlockFx fx = f.create();
                try {
                    float[] out = BlockFx.runArray(fx, in, Progress.NONE);
                    return java.util.Arrays.copyOfRange(out, lead, out.length);
                } finally {
                    if (fx instanceof AutoCloseable) try { ((AutoCloseable) fx).close(); } catch (Exception ignored) { }
                }
            }
        };
    }

    private Job offline(OfflineFactory f, double ratio) {
        return new Job() {
            @Override public double ratio() { return ratio; }

            @Override public String run(Target g, Progress p) throws Exception {
                return FxRunner.processOffline(g.snapshot, g.from, g.to, f.create(), sources, p);
            }

            @Override public float[] preview(float[] in, int lead, long startSample) throws Exception {
                OfflineFx fx = f.create();
                float[] out = fx.process(in, (double) (startSample - lead) / SR);
                int from = (int) Math.round(lead * fx.ratio());
                return java.util.Arrays.copyOfRange(out, Math.min(from, out.length), out.length);
            }
        };
    }

    private View previewBar(Target g, Supplier<Job> job, TextView status) { return previewBar(g, job, status, false); }

    /** What a cleaning job takes away: if words can be heard in it, it is set too strong. */
    private static Job removedBy(Job job) {
        return new Job() {
            @Override public double ratio() { return 1.0; }

            @Override public String run(Target g, Progress p) { throw new IllegalStateException(); }

            @Override public float[] preview(float[] in, int lead, long startSample) throws Exception {
                float[] out = job.preview(in, lead, startSample);
                for (int i = 0; i < out.length; i++) out[i] = in[lead + i] - out[i];
                return out;
            }
        };
    }

    /**
     * Play button and a switch between after, before and (for cleaning tools) only what was
     * removed. Switching while it plays goes on at the same word.
     */
    private View previewBar(Target g, Supplier<Job> job, TextView status, boolean withRemoved) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final int AFTER = 0, BEFORE = 1, REMOVED = 2;
        final int[] show = {AFTER};
        final boolean[] on = {false};
        IconButton play = new IconButton(this, Icons.PLAY, null).background(Theme.SURFACE2).scale(0.44f);
        play.setContentDescription("اسمع النتيجة");
        String[] names = withRemoved ? new String[]{"بعد", "قبل", "اللي انشال"} : new String[]{"بعد", "قبل"};
        TextView[] seg = new TextView[names.length];
        Runnable style = () -> {
            for (int i = 0; i < seg.length; i++) {
                boolean sel = i == show[0];
                seg[i].setBackground(sel ? Theme.rounded(Theme.TEXT, Theme.dpf(this, 20)) : null);
                seg[i].setTextColor(sel ? Theme.BG : Theme.TEXT2);
            }
            play.icon(on[0] ? Icons.STOP : Icons.PLAY);
        };
        final Runnable[] watch = new Runnable[1];
        watch[0] = () -> {
            if (!on[0]) return;
            if (!previewBusy.get() && (!preview.isPlaying() || preview.isRepeating())) { on[0] = false; status.setText(""); style.run(); return; }
            play.postDelayed(watch[0], 150);
        };
        java.util.function.Consumer<Boolean> start = keep -> {
            Job j = show[0] == BEFORE ? null : job.get();
            if (j == null && show[0] != BEFORE) return;
            if (show[0] == REMOVED) j = removedBy(j);
            on[0] = true;
            style.run();
            previewRun(g, j, show[0] == BEFORE, status, keep);
            play.removeCallbacks(watch[0]);
            play.postDelayed(watch[0], 300);
        };
        play.setOnClickListener(v -> {
            if (on[0]) { on[0] = false; preview.stop(); status.setText(""); style.run(); }
            else start.accept(false);
        });
        row.addView(play, new LinearLayout.LayoutParams(Theme.dp(this, 50), Theme.dp(this, 50)));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        int p = Theme.dp(this, 4);
        box.setPadding(p, p, p, p);
        box.setBackground(Theme.rounded(Theme.SURFACE2, Theme.dpf(this, 24)));
        for (int i = 0; i < seg.length; i++) {
            final int which = i;
            seg[i] = Theme.text(this, names[i], withRemoved ? 13 : 14, Theme.TEXT2, true);
            seg[i].setGravity(Gravity.CENTER);
            seg[i].setOnClickListener(v -> {
                if (show[0] == which && on[0]) return;
                show[0] = which;
                start.accept(on[0]);
                style.run();
            });
            box.addView(seg[i], new LinearLayout.LayoutParams(Theme.dp(this, i == REMOVED ? 76 : withRemoved ? 44 : 56), ViewGroup.LayoutParams.MATCH_PARENT));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Theme.dp(this, 48));
        lp.setMarginStart(Theme.dp(this, 8));
        row.addView(box, lp);
        style.run();
        return row;
    }

    private final AtomicBoolean previewBusy = new AtomicBoolean();
    private volatile int previewSerial;

    private void previewRun(Target g, Job job, boolean original, TextView status, boolean keepPlace) {
        if (!keepPlace) preview.stop();
        final int serial = ++previewSerial;
        previewBusy.set(true);
        status.setText(original ? "" : "أحضّر…");
        final long ctx = FxRunner.defaultContext();
        // Preview from the playhead when it is inside the target, else from its start.
        final Long own = g.listenAt == null ? null : g.listenAt.get();
        long ph = own != null ? own : engine.position();
        final long from = ph > g.from && ph < g.to - SR / 2 ? ph : g.from;
        final boolean fromHead = from != g.from;
        worker.execute(() -> {
            String err = null;
            try {
                int n = (int) Math.min(g.to - from, 10L * SR);
                long start = Math.max(0, from - (original ? 0 : ctx));
                int lead = (int) (from - start);
                float[] in = FxRunner.render(g.snapshot, start, lead + n, sources);
                float[] out = original ? in : job.preview(in, lead, from);
                if (serial == previewSerial) preview.play(out, keepPlace ? preview.position() : 0);
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            if (serial != previewSerial) return;   // another one was asked for meanwhile
            previewBusy.set(false);
            final String fe = err;
            String where = !fromHead ? "أول 10 ثواني" : own != null ? "10 ثواني من اللي قدامك" : "10 ثواني من المؤشر";
            runOnUiThread(() -> status.setText(fe == null ? where : "خطأ: " + fe));
        });
    }

    /** Process the target in the background and replace it with the result. */
    private void apply(Target g, String title, Job job) {
        preview.stop();
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(this, title, () -> cancelled.set(true));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        worker.execute(() -> {
            String err = null, src = null;
            try {
                src = job.run(g, frac -> {
                    card.update(frac);
                    return !cancelled.get();
                });
            } catch (Progress.Cancelled e) {
                err = null;
            } catch (OutOfMemoryError e) {
                err = "الذاكرة ما كفت. جرّب على جزء أصغر.";
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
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
                Clip c;
                if (Math.abs(job.ratio() - 1.0) > 1e-9) {
                    long newLen = sources.length(fs);
                    c = FxRunner.replaceStretch(live, g.from, g.to, fs, newLen);
                    if (g.scope == RANGE) timeline.selB = timeline.selA + newLen;
                } else {
                    c = FxRunner.replace(live, g.from, g.to, fs);
                }
                if (g.scope != RANGE) timeline.clearRange();
                timeline.selectedClipId = g.scope == CLIP ? c.id : null;
                afterEdit(true);
                snack(g.scope == WHOLE ? "تم ✓ على المسار كله" : g.scope == CLIP ? "تم ✓ على المقطع" : "تم ✓ على الجزء المحدد");
            });
        });
    }

    private LinearLayout box(Target g) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        View chips = scopeChips(g);
        if (chips != null) box.addView(chips);
        box.addView(Dialogs.note(this, g.label));
        return box;
    }

    private void stopPreview() {
        previewSerial++;
        previewBusy.set(false);
        preview.stop();
    }

    private void showFx(String title, LinearLayout box, Target g, Supplier<Job> job, String working, Runnable beforeApply) {
        showFx(title, box, g, false, job, working, beforeApply);
    }

    private void showFx(String title, LinearLayout box, Target g, boolean withRemoved, Supplier<Job> job, String working, Runnable beforeApply) {
        TextView status = Theme.text(this, "", 12.5f, Theme.TEXT2, false);
        toolPanel = Dialogs.dock(this, title, status, box, previewBar(g, job, status, withRemoved), "تطبيق", () -> {
            if (beforeApply != null) beforeApply.run();
            apply(g, working, job.get());
        }, null, null);
        toolPanel.setOnDismissListener(d -> stopPreview());
    }

    // ---- cleaning

    private void denoiseDialog() {
        Target g = target();
        if (g == null) return;
        LinearLayout box = box(g);
        Dialogs.Slider strength = new Dialogs.Slider(this, "القوة", 0, 100, 100, project.denoiseStrength * 100, v -> Math.round(v) + "%");
        box.addView(strength.view);
        box.addView(Dialogs.note(this, "100% ينظّف بالكامل. لو حسيت الصوت صار «مكتوم» نزّلها شوي (80–90%)."));
        box.addView(Dialogs.button(this, "أو حدد عينة الضوضاء بنفسك ←", false, () -> { preview.stop(); noisePrintDialog(); }));
        showFx("إزالة الضوضاء", box, g, true,
                () -> stream(() -> new DeepFilter(loadDenoiseModel(), strength.get() / 100f, threads())),
                "جاري تنظيف الصوت…", () -> project.denoiseStrength = strength.get() / 100f);
    }

    private void gateDialog() {
        Target g = target();
        if (g == null) return;
        float auto = NoiseGate.estimateThresholdDb(probe(g), SR);
        LinearLayout box = box(g);
        Dialogs.Slider thr = new Dialogs.Slider(this, "الحد (أي شي أهدى منه ينكتم)", -80, -10, 140, auto, v -> Math.round(v) + " dB");
        Dialogs.Slider red = new Dialogs.Slider(this, "مقدار الكتم", -60, 0, 60, -30, v -> Math.round(v) + " dB");
        final float[] release = {150f};
        box.addView(thr.view);
        box.addView(red.view);
        box.addView(Dialogs.note(this, "سرعة الإغلاق"));
        box.addView(Dialogs.chips(this, new String[]{"ناعم", "متوسط", "سريع"}, 1, i -> release[0] = i == 0 ? 300f : i == 1 ? 150f : 60f));
        box.addView(Dialogs.note(this, "الحد محسوب تلقائيًا من صوتك (" + Math.round(auto) + " dB)."));
        box.addView(Dialogs.note(this, "أو اضغط على مكان الضوضاء في الموجة والحد ينضبط منه:"));
        WavePicker picker = new WavePicker(this);
        addWave(box, picker, null);
        final long gFrom = g.from;
        picker.setListener((a, b) -> {
            float[] x = FxRunner.render(g.snapshot, gFrom + a, (int) Math.min(b - a, 20L * SR), sources);
            if (x.length < SR / 10) return;
            float lvl = Dsp.gainToDb(Dsp.rms(x));
            if (lvl > -100f) { thr.set(lvl + 6f); Dialogs.toast(this, "ضبطت الحد على " + Math.round(lvl + 6f) + " dB (فوق الضوضاء بـ 6)"); }
        });
        loadOverview(g.snapshot, g.from, g.to, picker, null, null);
        showFx("بوابة الضوضاء", box, g, () -> stream(() -> {
            NoiseGate.Params p = new NoiseGate.Params();
            p.thresholdDb = thr.get();
            p.reductionDb = red.get();
            p.releaseMs = release[0];
            return new NoiseGate(SR, p);
        }), "جاري تطبيق البوابة…", null);
    }

    private void deEsserDialog() {
        Target g = target();
        if (g == null) return;
        final float[] freq = {5500f};
        float[] sample = probe(g);
        LinearLayout box = box(g);
        Dialogs.Slider strength = new Dialogs.Slider(this, "القوة", 0, 100, 100, 50, v -> Math.round(v) + "%");
        box.addView(Dialogs.note(this, "نوع الصوت"));
        box.addView(Dialogs.chips(this, new String[]{"صوت رجالي", "صوت نسائي/حاد"}, 0, i -> freq[0] = i == 0 ? 5500f : 7000f));
        box.addView(strength.view);
        box.addView(Dialogs.note(this, "يخفّض الحدّة بس لحظة نطق السين والشين والصاد، وباقي الكلام ما يتأثر."));
        showFx("مزيل الصفير", box, g, () -> stream(() -> {
            float s = strength.get() / 100f;
            float thr = Dynamics.DeEsser.suggestThreshold(sample, SR, freq[0]) - 2f - 8f * s;
            return new Dynamics.DeEsser(SR, freq[0], thr, 3f + 9f * s);
        }), "جاري إزالة الصفير…", null);
    }

    private void deHumDialog() {
        Target g = target();
        if (g == null) return;
        DeHum.Hum hum = DeHum.detect(probe(g), SR);
        if (hum == null) {
            Dialogs.message(this, "مزيل الطنين", "ما لقيت طنين كهربائي واضح في هالجزء. إذا الضجة مثل صوت مكيف أو مروحة، استخدم «إزالة الضوضاء بعينة».");
            return;
        }
        LinearLayout box = box(g);
        TextView found = Theme.text(this, String.format(java.util.Locale.US, "لقيت طنين على %.1f هرتز", hum.hz), 15, Theme.AMBER, true);
        box.addView(found);
        Dialogs.Slider depth = new Dialogs.Slider(this, "قوة الإزالة", 10, 40, 30, 30, v -> Math.round(v) + " dB");
        box.addView(depth.view);
        box.addView(Dialogs.note(this, "يقص تردد الطنين وتوافقياته بس، كل واحد بعرض 4 هرتز، فصوتك ما يتأثر."));
        showFx("مزيل الطنين", box, g, () -> stream(() -> new DeHum(hum, depth.get(), SR)), "أشيل الطنين…", null);
    }

    private void deClickDialog() {
        Target g = target();
        if (g == null) return;
        final float[] sens = {12f};
        LinearLayout box = box(g);
        box.addView(Dialogs.note(this, "الحساسية"));
        box.addView(Dialogs.chips(this, new String[]{"خفيف", "عادي", "قوي"}, 1, i -> sens[0] = i == 0 ? 15f : i == 1 ? 12f : 9f));
        box.addView(Dialogs.note(this, "يدوّر على الطقطقات القصيرة (أقل من 5 ملي ثانية) اللي حولها هدوء، ويخفض حدّتها بس. الحروف مثل ت وك وس أطول من الطقطقة فما يلمسها. لو بقى شي جرّب «قوي»."));
        showFx("مزيل طقطقة الفم", box, g, () -> stream(() -> new DeClick(SR, sens[0])), "أشيل الطقطقة…", null);
    }

    /** Pauses: see on the waveform what will be cut, keep any of them with a tap, listen, then cut. */
    private void silenceDialog() {
        Target g = target();
        if (g == null) return;
        final PauseFinder finder = new PauseFinder(SR);
        final boolean[] ready = {false};
        final List<long[]> cuts = new ArrayList<>();       // relative to g.from
        final boolean[][] on = {new boolean[0]};
        final List<Long> kept = new ArrayList<>();         // a moment inside every pause the user keeps
        final int[] focus = {-1};
        LinearLayout box = box(g);
        WavePicker wave = new WavePicker(this);
        TextView info = Theme.text(this, "أدوّر على الفراغات…", 14, Theme.TEXT, true);

        IconButton play = WaveTools.icon(this, Icons.PLAY, "اسمع بعد القص", null).background(Theme.ACCENT);
        final boolean[] playing = {false};
        final int[] serial = {0};
        final long[] playFrom = {0};
        final List<long[]> heard = new ArrayList<>();
        final Runnable[] follow = new Runnable[1];
        follow[0] = () -> {
            if (playing[0] && !previewBusy.get() && !preview.isPlaying()) playing[0] = false;
            play.icon(playing[0] ? Icons.STOP : Icons.PLAY);
            if (!playing[0]) { wave.setHead(-1); return; }
            if (!previewBusy.get()) wave.setHead(Edits.beforeCuts(playFrom[0] + preview.position(), heard));
            play.postDelayed(follow[0], 40);
        };
        play.setOnClickListener(v -> {
            if (playing[0]) { playing[0] = false; serial[0]++; stopPreview(); follow[0].run(); return; }
            if (!ready[0]) return;
            preview.stop();
            // Start a little before the cut the user looks at, so the join itself is heard.
            heard.clear();
            for (int i = 0; i < cuts.size(); i++) if (on[0][i]) heard.add(cuts.get(i));
            long start = wave.visibleStart();
            if (focus[0] >= 0 && focus[0] < cuts.size()) start = cuts.get(focus[0])[0] - 2L * SR;
            else for (long[] c : heard) if (c[0] >= start) { start = Math.max(start, c[0] - 2L * SR); break; }
            playFrom[0] = Edits.afterCuts(Math.max(0, start), heard);
            final List<long[]> now = new ArrayList<>(heard);
            final long at = playFrom[0];
            final int mine = ++serial[0];
            playing[0] = true;
            previewBusy.set(true);
            worker.execute(() -> {
                Track work = g.snapshot.copy();
                for (int i = now.size() - 1; i >= 0; i--) Edits.rippleDeleteTrack(work, g.from + now.get(i)[0], g.from + now.get(i)[1]);
                long left = Edits.afterCuts(g.to - g.from, now) - at;
                float[] x = FxRunner.render(work, g.from + at, (int) Math.max(0, Math.min(left, 15L * SR)), sources);
                if (mine != serial[0]) return;
                preview.play(x);
                previewBusy.set(false);
            });
            play.removeCallbacks(follow[0]);
            follow[0].run();
        });
        LinearLayout listen = new LinearLayout(this);
        listen.setGravity(Gravity.CENTER_VERTICAL);
        listen.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(Theme.dp(this, 44), Theme.dp(this, 44));
        java.util.function.IntConsumer go = dir -> {
            if (cuts.isEmpty()) return;
            int n = focus[0];
            if (n < 0) {   // the first one from what is visible
                n = 0;
                while (n < cuts.size() - 1 && cuts.get(n)[1] < wave.visibleStart()) n++;
            } else n = Math.max(0, Math.min(cuts.size() - 1, n + dir));
            focus[0] = n;
            wave.show(cuts.get(n)[0], cuts.get(n)[1]);
        };
        listen.addView(WaveTools.icon(this, Icons.LEFT, "الفراغ السابق", () -> go.accept(-1)), nlp);
        listen.addView(play, new LinearLayout.LayoutParams(Theme.dp(this, 48), Theme.dp(this, 48)));
        listen.addView(WaveTools.icon(this, Icons.RIGHT, "الفراغ التالي", () -> go.accept(1)), nlp);
        addWave(box, wave, listen);
        info.setPadding(0, Theme.dp(this, 10), 0, 0);
        box.addView(info);
        box.addView(Dialogs.note(this, "الأحمر هو اللي بينقص. اضغط على أي واحد عشان تخليه، واضغطه مرة ثانية ترجعه للقص."));

        Dialogs.Slider minLen = new Dialogs.Slider(this, "أي فراغ أطول من", 0.2f, 3f, 28, 0.7f, v -> fmtSec(v));
        Dialogs.Slider keep = new Dialogs.Slider(this, "خلّه بطول", 0.1f, 1f, 18, 0.35f, v -> String.format(java.util.Locale.US, "%.2f ث", v));
        Dialogs.Slider thr = new Dialogs.Slider(this, "مستوى الصمت", -80, -10, 70, -45, v -> Math.round(v) + " dB");
        Switch small = styledSwitch("تجاهل الطقطقات والنفس", true);
        Switch join = styledSwitch("ادمج الصوت قطعة وحدة بعدها", prefs.silenceJoin());

        Runnable tell = () -> {
            long cut = 0;
            int n = 0;
            for (int i = 0; i < cuts.size(); i++) if (on[0][i]) { n++; cut += cuts.get(i)[1] - cuts.get(i)[0]; }
            long total = g.to - g.from;
            info.setText(n == 0 ? (cuts.isEmpty() ? "ما فيه فراغات بهالإعدادات" : "ما فيه شي محدد للقص")
                    : "ينقص " + n + " فراغ (" + fmtSec(cut / (float) SR) + ")، والمدة من " + Theme.time(total, SR, false) + " إلى " + Theme.time(total - cut, SR, false));
        };
        Runnable find = () -> {
            if (!ready[0]) return;
            if (playing[0]) play.performClick();
            cuts.clear();
            cuts.addAll(FxRunner.pauseCuts(finder, 0, thr.get(), minLen.get(), keep.get(), small.isChecked()));
            on[0] = new boolean[cuts.size()];
            for (int i = 0; i < cuts.size(); i++) {
                on[0][i] = true;
                for (long k : kept) if (k >= cuts.get(i)[0] && k < cuts.get(i)[1]) on[0][i] = false;
            }
            focus[0] = -1;
            wave.setCuts(cuts, on[0]);
            tell.run();
        };
        wave.setCuts(cuts, on[0]);
        wave.setCutListener(i -> {
            if (playing[0]) play.performClick();
            on[0][i] = !on[0][i];
            long[] c = cuts.get(i);
            if (on[0][i]) kept.removeIf(k -> k >= c[0] && k < c[1]);
            else kept.add((c[0] + c[1]) / 2);
            focus[0] = i;
            wave.invalidate();
            tell.run();
        });
        float[][] presets = {{1.2f, 0.7f}, {0.7f, 0.35f}, {0.4f, 0.2f}};
        View speed = Dialogs.chips(this, new String[]{"هادي", "متوسط", "سريع"}, 1, i -> {
            minLen.set(presets[i][0]);
            keep.set(presets[i][1]);
            find.run();
        });
        box.addView(speed);
        minLen.onChange(find);
        keep.onChange(find);
        thr.onChange(find);
        small.setOnCheckedChangeListener((v, c) -> find.run());
        box.addView(minLen.view);
        box.addView(keep.view);
        box.addView(thr.view);
        box.addView(small);
        box.addView(join);
        box.addView(Dialogs.note(this, "مستوى الصمت محسوب من تسجيلك. إذا فيه فراغات ما انلقت ارفعه، وإذا أكل من الكلام نزّله. مع الدمج أي تأثير تحطه بعدين يمشي على الصوت كله."));
        loadOverview(g.snapshot, g.from, g.to, wave, finder, () -> {
            ready[0] = true;
            thr.set(finder.autoThresholdDb());
            find.run();
        });
        toolPanel = Dialogs.dock(this, "إزالة الصمت", null, box, null, "تطبيق", () -> {
            if (!ready[0]) { Dialogs.toast(this, "لحظة، لسه أقرأ الصوت"); return; }
            prefs.silenceJoin(join.isChecked());
            List<long[]> chosen = new ArrayList<>();
            for (int i = 0; i < cuts.size(); i++) if (on[0][i]) chosen.add(new long[]{g.from + cuts.get(i)[0], g.from + cuts.get(i)[1]});
            runSilence(g, chosen, join.isChecked());
        }, null, null, 0.56f);
        toolPanel.setOnDismissListener(d -> { playing[0] = false; serial[0]++; stopPreview(); });
    }

    private void runSilence(Target g, List<long[]> cuts, boolean join) {
        long sum = 0;
        for (long[] c : cuts) sum += c[1] - c[0];
        final long removed = sum;
        final boolean[] joined = {false};
        rework(g.track, "أشيل الفراغات…", (work, p) -> {
            long[] now = Edits.spanOf(work, g.from, g.to);
            // Nothing to cut, but the sound is still in pieces (from an earlier run): join them anyway.
            if (cuts.isEmpty() && !(join && now != null && Edits.countIn(work, now[0], now[1]) > 1)) return null;
            for (int i = cuts.size() - 1; i >= 0; i--) Edits.rippleDeleteTrack(work, cuts.get(i)[0], cuts.get(i)[1]);
            if (join) {
                long[] sp = Edits.spanOf(work, g.from, g.to - removed);
                if (sp != null && Edits.countIn(work, sp[0], sp[1]) > 1) FxRunner.join(work, sp[0], sp[1], sources, p);
            }
            return "";
        }, id -> {
            Edits.followCuts(project, trackById(g.track.id), cuts);
            if (g.scope == RANGE) timeline.selB = Math.max(timeline.selA, timeline.selB - removed);
            else timeline.clearRange();
            timeline.selectedClipId = null;
            joined[0] = true;
        }, () -> cuts.isEmpty() ? (joined[0] ? "ما فيه فراغات محددة، ودمجت القطع" : "ما فيه شي ينقص")
                : "شلت " + cuts.size() + " فراغ (" + fmtSec(removed / (float) SR) + ")" + (join ? " ودمجت الصوت" : ""));
    }

    // ---- improving

    private void broadcastDialog() {
        Target g = target();
        if (g == null) return;
        float[] sample = probe(g);
        LinearLayout box = box(g);
        Dialogs.Slider amount = new Dialogs.Slider(this, "القوة", 0, 100, 100, 60, v -> Math.round(v) + "%");
        box.addView(amount.view);
        box.addView(Dialogs.note(this, "يشيل الطنين الواطي، ويوحّد قوة صوتك بكمبرسر ناعم، ويضيف وضوح للكلام. أفضل شي بعد إزالة الضوضاء."));
        showFx("صوت إذاعي", box, g, () -> stream(() -> Dynamics.broadcast(SR, amount.get() / 100f, sample)),
                "جاري تحسين الصوت…", null);
    }

    private void throatDialog() {
        Target g = target();
        if (g == null) return;
        float[] sample = probe(g);
        LinearLayout box = box(g);
        Dialogs.Slider strength = new Dialogs.Slider(this, "القوة", 0, 100, 100, 40, v -> Math.round(v) + "%");
        box.addView(Dialogs.chips(this, new String[]{"خفيف", "مريح", "قوي"}, 1, i -> strength.set(i == 0 ? 20 : i == 1 ? 40 : 75)));
        box.addView(strength.view);
        Switch attacks = styledSwitch("نعّم ضربة الهمزة وسط الكلام", true);
        box.addView(attacks);
        box.addView(Dialogs.note(this, "يحلل صوتك ويلقى التردد اللي يعطيه الإحساس الحلقي، ويخفضه بهدوء بدون ما يغيّر شخصية صوتك. لو حسيت الصوت صار ضعيف نزّل القوة. الأفضل تستخدمه بعد إزالة الضوضاء وقبل «صوت إذاعي»."));
        showFx("تخفيف الصوت الحلقي", box, g,
                () -> stream(() -> ThroatSoften.create(SR, strength.get() / 100f, attacks.isChecked(), sample)),
                "أريّح نبرة الصوت…", null);
    }

    private void compressorDialog() {
        Target g = target();
        if (g == null) return;
        float[] sample = probe(g);
        float speech = Dynamics.speechLevel(sample, SR);
        float[][] pr = {{speech - 4, 2}, {speech - 8, 3}, {speech - 14, 5}};
        float[] auto = new float[3];
        for (int i = 0; i < 3; i++) {
            final float[] q = pr[i];
            auto[i] = Dynamics.matchMakeup(SR, sample, () -> {
                Dynamics.CompParams c = new Dynamics.CompParams();
                c.thresholdDb = q[0]; c.ratio = q[1]; c.makeupDb = 0f;
                return new Dynamics.Compressor(SR, c);
            });
        }
        LinearLayout box = box(g);
        Dialogs.Slider thr = new Dialogs.Slider(this, "الحد (Threshold)", -50, 0, 100, Math.round(pr[1][0]), v -> Math.round(v) + " dB");
        Dialogs.Slider ratio = new Dialogs.Slider(this, "النسبة (Ratio)", 1, 10, 18, 3, v -> String.format(java.util.Locale.US, "%.1f:1", v));
        Dialogs.Slider makeup = new Dialogs.Slider(this, "رفع بعد الضغط (Makeup)", 0, 18, 36, auto[1], v -> "+" + String.format(java.util.Locale.US, "%.1f dB", v));
        final float[][] times = {{5f, 120f}};
        box.addView(Dialogs.chips(this, new String[]{"خفيف", "متوسط", "قوي"}, 1, i -> {
            thr.set(pr[i][0]); ratio.set(pr[i][1]); makeup.set(auto[i]);
        }));
        box.addView(thr.view);
        box.addView(ratio.view);
        box.addView(makeup.view);
        box.addView(Dialogs.note(this, "السرعة"));
        box.addView(Dialogs.chips(this, new String[]{"سريع", "عادي", "بطيء"}, 1, i -> times[0] = i == 0 ? new float[]{2f, 60f} : i == 1 ? new float[]{5f, 120f} : new float[]{15f, 300f}));
        box.addView(Dialogs.note(this, "أي صوت أعلى من الحد ينضغط بالنسبة المختارة، وبعدها يرتفع الكل بمقدار «الرفع». الرفع محسوب تلقائيًا عشان يبقى مستوى صوتك نفسه."));
        showFx("كمبرسر", box, g, () -> stream(() -> {
            Dynamics.CompParams p = new Dynamics.CompParams();
            p.thresholdDb = thr.get();
            p.ratio = ratio.get();
            p.makeupDb = makeup.get();
            p.attackMs = times[0][0];
            p.releaseMs = times[0][1];
            return new Dynamics.Compressor(SR, p);
        }), "جاري الضغط…", null);
    }

    private void eqDialog() {
        Target g = target();
        if (g == null) return;
        LinearLayout box = box(g);
        Switch lowCut = styledSwitch("قص الطنين الواطي (أقل من 80 Hz)", true);
        Dialogs.Slider bass = new Dialogs.Slider(this, "باس", -12, 12, 48, 0, EditorActivity::fmtDb);
        Dialogs.Slider mid = new Dialogs.Slider(this, "وسط", -12, 12, 48, 0, EditorActivity::fmtDb);
        Dialogs.Slider treble = new Dialogs.Slider(this, "حدّة", -12, 12, 48, 0, EditorActivity::fmtDb);
        box.addView(Dialogs.chips(this, new String[]{"وضوح الكلام", "دفء", "بدون"}, -1, i -> {
            float[][] pr = {{-2, 1, 3}, {3, 0, -1.5f}, {0, 0, 0}};
            bass.set(pr[i][0]); mid.set(pr[i][1]); treble.set(pr[i][2]);
        }));
        box.addView(lowCut);
        box.addView(bass.view);
        box.addView(mid.view);
        box.addView(treble.view);
        showFx("إيكولايزر", box, g, () -> stream(() -> {
            Dynamics.EqParams p = new Dynamics.EqParams();
            p.lowCut = lowCut.isChecked();
            p.bassDb = bass.get();
            p.midDb = mid.get();
            p.trebleDb = treble.get();
            return new Dynamics.Eq(SR, p);
        }), "جاري التطبيق…", null);
    }

    private void normalizeDialog() {
        Target g = target();
        if (g == null) return;
        LinearLayout box = box(g);
        final int[] mode = {0};
        box.addView(Dialogs.chips(this, new String[]{"‎−16 LUFS", "‎−14 LUFS", "ذروة ‎−1 dB"}, 0, i -> mode[0] = i));
        box.addView(Dialogs.note(this, "‎−16 LUFS مناسب للكلام والبودكاست، و‎−14 LUFS نفس مستوى يوتيوب. «الذروة» يرفع لين أعلى نقطة توصل ‎−1 dB."));
        toolPanel = Dialogs.dock(this, "توحيد مستوى الصوت", null, box, null, "تطبيق", () -> runNormalize(g, mode[0]), null, null);
    }

    private void runNormalize(Target g, int mode) {
        Dialogs.ProgressCard card = Dialogs.progress(this, "أقيس مستوى الصوت…", null);
        worker.execute(() -> {
            Loudness.Meter meter = new Loudness.Meter(SR);
            float peak = 0f;
            for (long p = g.from; p < g.to; p += 65536) {
                float[] b = FxRunner.render(g.snapshot, p, (int) Math.min(65536, g.to - p), sources);
                meter.add(b, 0, b.length);
                peak = Math.max(peak, Dsp.peak(b));
                card.update((float) (p - g.from) / (g.to - g.from));
            }
            float lufs = meter.integrated();
            float delta;
            if (mode == 2) delta = peak < 1e-5f ? 0 : Dsp.gainToDb(Dsp.dbToGain(-1f) / peak);
            else delta = lufs <= -69.9f ? 0 : (mode == 0 ? -16f : -14f) - lufs;
            final float d = Math.max(-30f, Math.min(30f, delta));
            final boolean overPeak = mode != 2 && peak * Dsp.dbToGain(d) > 1f;
            runOnUiThread(() -> {
                card.dismiss();
                if (Math.abs(d) < 0.05f) { Dialogs.toast(this, "المستوى مضبوط أصلًا"); return; }
                Track live = trackById(g.track.id);
                if (live == null) return;
                if (g.wholeClip) {
                    Clip c = live.find(g.clipId);
                    if (c == null) return;
                    history.save(project);
                    c.gainDb += d;
                } else if (g.scope == WHOLE) {
                    history.save(project);
                    live.gainDb = d;
                } else {
                    apply(g, "جاري التطبيق…", stream(() -> new Dynamics.Gain(d)));
                    return;
                }
                afterEdit(true);
                String msg = "غيّرت المستوى " + fmtDb(d);
                if (overPeak) msg += " (القمم العالية تنضبط تلقائيًا وقت التصدير)";
                snack(msg);
            });
        });
    }

    // ---- changing

    private static final String[] VOICE_PRESETS = {"خفيف", "متوسط", "أعمق", "أنعم"};
    private static final float[][] VOICE_VALUES = {
            {-1f, 0.95f, 0.3f, 0f},
            {-2f, 0.92f, 0.35f, 0f},
            {-3.5f, 0.88f, 0.35f, -0.5f},
            {1.5f, 1.07f, 0.35f, 0.4f}};

    private void voiceDialog() {
        Target g = target();
        if (g == null) return;
        LinearLayout box = box(g);
        Dialogs.Slider pitch = new Dialogs.Slider(this, "الطبقة", -6, 6, 48, project.voicePitch,
                v -> (v > 0 ? "+" : "") + String.format(java.util.Locale.US, "%.1f", v));
        Dialogs.Slider formant = new Dialogs.Slider(this, "خامة الصوت (حجم الحنجرة)", -20, 20, 40, (project.voiceFormant - 1f) * 100f,
                v -> (v > 0 ? "+" : "") + Math.round(v) + "%");
        Dialogs.Slider variation = new Dialogs.Slider(this, "تمويه إضافي", 0, 1, 20, project.voiceVariation,
                v -> Math.round(v * 100) + "%");
        Dialogs.Slider tilt = new Dialogs.Slider(this, "دفء ↔ وضوح", -4, 4, 32, project.voiceTilt,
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
        box.addView(Dialogs.note(this, "يغيّر الطبقة وخامة الصوت كل وحدة لحالها مع تمويه عشوائي ثابت لهذا المشروع. استخدم نفس الإعداد في كل تسجيلاتك عشان يبقى «صوت القناة» واحد. نصيحة: نظّف الضوضاء قبل تغيير الصوت."));
        showFx("مغيّر الهوية", box, g, () -> {
            VoiceIdentity.Params p = new VoiceIdentity.Params();
            p.pitch = pitch.get();
            p.formant = 1f + formant.get() / 100f;
            p.variation = variation.get();
            p.tilt = tilt.get();
            p.seed = project.voiceSeed;
            return offline(() -> new VoiceIdentity(SR, p), 1.0);
        }, "جاري تغيير الصوت…", () -> {
            project.voicePitch = pitch.get();
            project.voiceFormant = 1f + formant.get() / 100f;
            project.voiceVariation = variation.get();
            project.voiceTilt = tilt.get();
        });
    }

    private static final float[][] TUNE_VALUES = {{0.85f, 0.7f}, {1f, 0.3f}, {1f, 0f}};

    private void tuneDialog() {
        Target g = target();
        if (g == null) return;
        LinearLayout box = box(g);
        final int[] pick = {Math.max(0, Math.min(AutoTune.SCALES.length - 1, project.tuneScale)), project.tuneRoot};
        Dialogs.Slider strength = new Dialogs.Slider(this, "القوة", 0, 100, 100, project.tuneStrength * 100, v -> Math.round(v) + "%");
        Dialogs.Slider natural = new Dialogs.Slider(this, "الطبيعية (يحافظ على العُرَب والاهتزاز)", 0, 100, 100, project.tuneNatural * 100, v -> Math.round(v) + "%");
        Dialogs.Slider tuning = new Dialogs.Slider(this, "الدوزان", -50, 50, 100, project.tuneCents,
                v -> "\u200e" + (v > 0 ? "+" : "") + Math.round(v) + "\u200e سنت");
        int preset = -1;
        for (int i = 0; i < TUNE_VALUES.length; i++)
            if (Math.abs(TUNE_VALUES[i][0] - project.tuneStrength) < 0.006f && Math.abs(TUNE_VALUES[i][1] - project.tuneNatural) < 0.006f) preset = i;
        box.addView(Dialogs.chips(this, new String[]{"طبيعي", "واضح", "روبوت"}, preset, i -> {
            strength.set(TUNE_VALUES[i][0] * 100);
            natural.set(TUNE_VALUES[i][1] * 100);
        }));

        String[] scales = new String[AutoTune.SCALES.length];
        for (int i = 0; i < scales.length; i++) scales[i] = AutoTune.SCALES[i].name;
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        TextView notes = Dialogs.note(this, "");
        final boolean[] touched = {false};
        Runnable names = () -> notes.setText(pick[0] == 0 ? "كل نغمات البيانو، بدون ربع تون. حدد المقام عشان الضبط يكون أدق."
                : "النغمات: " + AutoTune.notes(pick[0], pick[1]));
        Runnable show = () -> {
            rows.removeAllViews();
            rows.addView(Dialogs.note(this, "المقام"));
            rows.addView(pickRow(scales, pick[0], i -> { pick[0] = i; touched[0] = true; names.run(); }));
            rows.addView(Dialogs.note(this, "درجة الركوز"));
            rows.addView(pickRow(AutoTune.NOTES, pick[1], i -> { pick[1] = i; touched[0] = true; names.run(); }));
            names.run();
        };
        show.run();
        TextView found = Dialogs.note(this, "");
        found.setVisibility(View.GONE);
        final boolean alone = aloneInProject(g.track);
        final boolean[] busy = {false};
        // asked = the user pressed the button; otherwise it runs by itself the first time.
        java.util.function.Consumer<Boolean> detect = asked -> {
            if (busy[0]) return;
            busy[0] = true;
            touched[0] = false;
            found.setVisibility(View.VISIBLE);
            found.setText("أسمع الغناء وأدوّر المقام…");
            worker.execute(() -> {
                AutoTune.Found f = null;
                try {
                    f = AutoTune.detect(FxRunner.render(g.snapshot, g.from, (int) Math.min(g.to - g.from, 60L * SR), sources), SR);
                } catch (Throwable ignored) { }
                final AutoTune.Found r = f;
                runOnUiThread(() -> {
                    busy[0] = false;
                    if (r == null) { found.setText("ما لقيت غناء واضح يكفي أعرف منه المقام. حدده بنفسك."); return; }
                    String what = AutoTune.SCALES[r.scale].name + " على " + AutoTune.NOTES[r.root];
                    // A wrong maqam does more harm than none: without being asked, only a sure one is chosen.
                    if (touched[0] || !r.sure && !asked) {
                        found.setText((r.sure ? "الأقرب من صوتك: " : "يمكن يكون ") + what + (r.sure ? "." : "، بس مو متأكد. اختره من فوق إذا هو."));
                        return;
                    }
                    pick[0] = r.scale;
                    pick[1] = r.root;
                    // With music around, the voice has to follow the music, not its own drift.
                    if (alone) tuning.set(r.cents);
                    show.run();
                    found.setText(r.sure ? "الأقرب: " + what + ". إذا مو هو غيّره من فوق."
                            : "يمكن يكون " + what + "، بس مو متأكد. تأكد منه وغيّره إذا مو هو.");
                });
            });
        };
        box.addView(rows);
        box.addView(notes);
        box.addView(found);
        box.addView(Dialogs.button(this, "اكتشف المقام من صوتي", false, () -> detect.accept(true)));
        box.addView(strength.view);
        box.addView(natural.view);
        box.addView(tuning.view);
        box.addView(Dialogs.note(this, "حطه على مسار الغناء لحاله بدون موسيقى، وبعد إزالة الضوضاء وقبل الصدى. إذا العود أو الموسيقى مدوزنة أعلى أو أوطى من العادي (لا = 440) عدّل «الدوزان»."));
        showFx("أوتوتيون", box, g, () -> {
            AutoTune.Params p = new AutoTune.Params();
            p.scale = pick[0];
            p.root = pick[1];
            p.cents = tuning.get();
            p.strength = strength.get() / 100f;
            p.natural = natural.get() / 100f;
            return offline(() -> new AutoTune(SR, p), 1.0);
        }, "أضبط النغمات…", () -> {
            project.tuneScale = pick[0];
            project.tuneRoot = pick[1];
            project.tuneCents = tuning.get();
            project.tuneStrength = strength.get() / 100f;
            project.tuneNatural = natural.get() / 100f;
        });
        if (project.tuneScale < 0) detect.accept(false);
    }

    /** Chips that scroll sideways and start with the chosen one in view. */
    private View pickRow(String[] names, int selected, java.util.function.Consumer<Integer> onPick) {
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = Dialogs.chips(this, names, selected, onPick);
        hs.addView(chips);
        View c = chips.getChildAt(selected);
        hs.post(() -> c.requestRectangleOnScreen(new android.graphics.Rect(0, 0, c.getWidth(), 1), true));
        return hs;
    }

    /** True when no other track has music the voice should be in tune with. */
    private boolean aloneInProject(Track t) {
        for (Track o : project.tracks) if (!o.id.equals(t.id) && !o.click && !o.sfx && !o.clips.isEmpty()) return false;
        return true;
    }

    private void tempoDialog() {
        Target g = target();
        if (g == null) return;
        LinearLayout box = box(g);
        Dialogs.Slider speed = new Dialogs.Slider(this, "السرعة", 50, 200, 150, 100,
                v -> "×" + String.format(java.util.Locale.US, "%.2f", v / 100f));
        box.addView(Dialogs.chips(this, new String[]{"×0.8", "×0.9", "×1.1", "×1.2", "×1.5"}, -1, i -> {
            float[] v = {80, 90, 110, 120, 150};
            speed.set(v[i]);
        }));
        box.addView(speed.view);
        Switch keep = styledSwitch("خلّ طبقة الصوت نفسها", true);
        box.addView(keep);
        box.addView(Dialogs.note(this, "أكبر من ×1 أسرع وأقصر، وأصغر من ×1 أبطأ وأطول. اللي بعده في نفس المسار يتحرك معه تلقائيًا."));
        showFx("التسريع والتبطيء", box, g, () -> {
            double t = speed.get() / 100.0;
            boolean k = keep.isChecked();
            return offline(() -> OfflineFx.tempo(SR, t, k), 1.0 / t);
        }, "جاري تغيير السرعة…", null);
    }

    // ---- musicians: beat tempo/key and metronome

    private Track firstLoopTrack() {
        for (Track t : project.tracks) if (t.loop && !t.click && !t.clips.isEmpty()) return t;
        return null;
    }

    private Track metronomeTrack() {
        for (Track t : project.tracks) if (t.click) return t;
        return null;
    }

    /** Average of the last taps, in BPM (0 until 3 taps). */
    private static final class TapTempo {
        private final long[] taps = new long[8];
        private int n;

        float tap() {
            long now = System.currentTimeMillis();
            if (n > 0 && now - taps[(n - 1) % taps.length] > 2500) n = 0; // a pause starts again
            taps[n % taps.length] = now;
            n++;
            int m = Math.min(n, taps.length);
            if (m < 3) return 0f;
            long first = taps[(n - m) % taps.length], last = taps[(n - 1) % taps.length];
            return 60000f * (m - 1) / Math.max(1, last - first);
        }
    }

    private void beatPanel(Track t) {
        if (engine.isBusy()) engine.stop();
        // Base tempo: known, or measured from the beat itself.
        if (t.bpm <= 0) {
            String src = t.beatSrc != null ? t.beatSrc : (t.clips.isEmpty() ? null : t.clips.get(0).src);
            if (src != null) {
                int n = (int) Math.min(sources.length(src), 60L * SR);
                float[] x = new float[n];
                sources.read(src, 0, x, 0, n);
                float est = Tempo.estimateBpm(x, SR);
                if (est > 0) t.bpm = Math.round(est * 10f) / 10f / Math.max(0.01f, t.tempo);
            }
        }
        final float base = t.bpm;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView big = Theme.text(this, "", 30, Theme.TEXT, true);
        big.setGravity(Gravity.CENTER);
        box.addView(big, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Dialogs.Slider speed = new Dialogs.Slider(this, "السرعة", 50, 150, 200, t.tempo * 100f, v -> Math.round(v) + "%");
        Dialogs.Slider key = new Dialogs.Slider(this, "النغمة (بالنص تون)", -6, 6, 24, t.semis,
                v -> (v > 0 ? "+" : "") + String.format(java.util.Locale.US, "%.1f", v));
        Runnable show = () -> big.setText(base > 0 ? Math.round(base * speed.get() / 100f) + " BPM" : Math.round(speed.get()) + "%");
        speed.onChange(show);
        show.run();
        box.addView(speed.view);
        if (base > 0) {
            box.addView(Dialogs.chips(this, new String[]{"−10", "−5", "−1", "+1", "+5", "+10"}, -1, i -> {
                int[] d = {-10, -5, -1, 1, 5, 10};
                float bpmNow = base * speed.get() / 100f + d[i];
                speed.set(bpmNow / base * 100f);
                show.run();
            }));
            TapTempo tap = new TapTempo();
            TextView tapBtn = Dialogs.button(this, "👆 اضغط مع الإيقاع اللي تبيه (Tap)", false, () -> { });
            tapBtn.setOnClickListener(v -> {
                float bpm = tap.tap();
                if (bpm > 0) { speed.set(bpm / base * 100f); show.run(); }
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = Theme.dp(this, 8);
            box.addView(tapBtn, tlp);
        }
        box.addView(key.view);
        box.addView(Dialogs.note(this, "السرعة تغيّر الـ BPM بدون ما تتغير النغمة، والنغمة ترفع أو تنزّل الإيقاع بدون ما تتغير السرعة (مفيد لو الإيقاع فيه آلات ونغمته لازم توافق العود). الإيقاع يبقى يتكرر بسلاسة."));
        TextView pstatus = Theme.text(this, "", 12.5f, Theme.TEXT2, false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, Theme.dp(this, 10), 0, 0);
        row.addView(Dialogs.button(this, "▶ اسمع", true, () -> {
            preview.stop();
            pstatus.setText("جاري التحضير…");
            double tp = speed.get() / 100.0, st = key.get();
            worker.execute(() -> {
                try {
                    String src = beatSource(t);
                    int n = (int) Math.min(sources.length(src), 14L * SR);
                    float[] x = new float[n];
                    sources.read(src, 0, x, 0, n);
                    preview.play(Tempo.changeLoop(x, SR, tp, st, false));
                    runOnUiThread(() -> pstatus.setText("تسمع أول ثواني بالإعداد الجديد"));
                } catch (Throwable e) {
                    runOnUiThread(() -> pstatus.setText("خطأ: " + e.getMessage()));
                }
            });
        }));
        row.addView(new View(this), new LinearLayout.LayoutParams(Theme.dp(this, 8), 1));
        row.addView(Dialogs.button(this, "■", false, () -> { preview.stop(); pstatus.setText(""); }));
        box.addView(row);
        box.addView(pstatus);
        Dialogs.dock(this, "سرعة ونغمة الإيقاع", null, box, null, "تطبيق", () -> applyBeat(t, speed.get() / 100f, key.get()), null, null)
                .setOnDismissListener(d -> preview.stop());
    }

    /** The untouched beat of a track; a track without one is first mixed into one source. */
    private String beatSource(Track t) throws IOException {
        if (t.beatSrc != null && sources.length(t.beatSrc) > 0) return t.beatSrc;
        long from = 0, to = t.end();
        Track copy = t.copy();
        copy.loop = false;
        String src = FxRunner.process(copy, from, to, 0, new Dynamics.Gain(0), sources, Progress.NONE);
        runOnUiThread(() -> { t.beatSrc = src; save(); });
        t.beatSrc = src;
        return src;
    }

    private void applyBeat(Track t, float tempo, float semis) {
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(this, "أجهّز الإيقاع…", null);
        final boolean loop = t.loop;
        worker.execute(() -> {
            String err = null, out = null;
            long len = 0;
            try {
                String src = beatSource(t);
                card.update(0.2f);
                if (Math.abs(tempo - 1f) < 0.005f && Math.abs(semis) < 0.01f) {
                    out = src;
                    len = sources.length(src);
                } else {
                    int n = (int) sources.length(src);
                    float[] x = new float[n];
                    sources.read(src, 0, x, 0, n);
                    float[] y = Tempo.changeLoop(x, SR, tempo, semis, loop);
                    card.update(0.85f);
                    out = Ids.next();
                    try (com.mohammed.audiostudio.audio.SourceWriter w = sources.newWriter(out)) { w.write(y, 0, y.length); }
                    len = y.length;
                }
            } catch (OutOfMemoryError e) {
                err = "الذاكرة ما كفت لهالإيقاع.";
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String fe = err, fo = out;
            final long fl = len;
            runOnUiThread(() -> {
                card.dismiss();
                if (fe != null) { Dialogs.message(this, "ما زبطت", fe); return; }
                Track live = trackById(t.id);
                if (live == null || fo == null) return;
                history.save(project);
                live.clips.clear();
                Clip c = new Clip();
                c.id = Ids.next();
                c.src = fo;
                c.length = fl;
                c.fadeIn = loop ? 0 : Edits.EDGE_FADE;
                c.fadeOut = loop ? 0 : Edits.EDGE_FADE;
                live.clips.add(c);
                live.tempo = tempo;
                live.semis = semis;
                live.beatSrc = t.beatSrc;
                afterEdit(true);
                Dialogs.toast(this, live.bpm > 0 ? "الإيقاع الحين " + Math.round(live.bpm * tempo) + " BPM ✓" : "تم ✓");
            });
        });
    }

    private void metronomeDialog() {
        if (engine.isBusy()) engine.stop();
        Track existing = metronomeTrack();
        Track beat = firstLoopTrack();
        float initial = existing != null && existing.bpm > 0 ? existing.bpm
                : beat != null && beat.bpm > 0 ? beat.bpm * beat.tempo : 90f;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView big = Theme.text(this, "", 30, Theme.TEXT, true);
        big.setGravity(Gravity.CENTER);
        box.addView(big, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Dialogs.Slider bpm = new Dialogs.Slider(this, "السرعة", 40, 220, 180, initial, v -> Math.round(v) + " BPM");
        Runnable show = () -> big.setText(Math.round(bpm.get()) + " BPM");
        bpm.onChange(show);
        show.run();
        box.addView(bpm.view);
        TapTempo tap = new TapTempo();
        TextView tapBtn = Dialogs.button(this, "👆 اضغط مع الإيقاع (Tap)", false, () -> { });
        tapBtn.setOnClickListener(v -> { float b = tap.tap(); if (b > 0) { bpm.set(b); show.run(); } });
        box.addView(tapBtn);
        final int[] meter = {4};
        box.addView(Dialogs.note(this, "الميزان"));
        int[] meters = {2, 3, 4, 6};
        int sel = existing != null && existing.semis > 0 ? java.util.Arrays.binarySearch(meters, Math.round(existing.semis)) : 2;
        if (sel < 0) sel = 2;
        meter[0] = meters[sel];
        box.addView(Dialogs.chips(this, new String[]{"2/4", "3/4", "4/4", "6/8"}, sel, i -> meter[0] = meters[i]));
        if (beat != null && beat.bpm > 0) {
            box.addView(Dialogs.button(this, "خذ سرعة الإيقاع (" + Math.round(beat.bpm * beat.tempo) + ")", false, () -> {
                bpm.set(beat.bpm * beat.tempo);
                show.run();
            }));
        }
        box.addView(Dialogs.note(this, "المترونوم يتكرر ويتسمع وقت التشغيل والتسجيل، وما يطلع في الملف المصدّر. تقدر تكتمه من الميكسر."));
        Runnable build = () -> {
            float b = Math.round(bpm.get());
            float[] bar = Tempo.metronomeBar(SR, b, meter[0]);
            String id = Ids.next();
            try (com.mohammed.audiostudio.audio.SourceWriter w = sources.newWriter(id)) {
                w.write(bar, 0, bar.length);
            } catch (IOException e) {
                Dialogs.message(this, "خطأ", e.getMessage());
                return;
            }
            history.save(project);
            Track m = metronomeTrack();
            if (m == null) {
                m = project.addTrack("مترونوم");
                m.click = true;
                m.loop = true;
                m.gainDb = -6f;
            }
            m.clips.clear();
            Clip c = new Clip();
            c.id = Ids.next();
            c.src = id;
            c.length = bar.length;
            m.clips.add(c);
            m.bpm = b;
            m.tempo = 1f;
            m.semis = meter[0]; // remembered meter
            afterEdit(true);
            Dialogs.toast(this, "المترونوم على " + Math.round(b) + " BPM ✓");
        };
        Dialogs.dock(this, "مترونوم", null, box, null, existing == null ? "إضافة" : "تحديث", build, null, null);
    }

    // ---- noise print

    /** Target on the selected track: 0 = whole track, 1 = selected clip, 2 = selected range. */
    private Target targetFor(int mode) {
        Track t = timeline.selectedTrackOrNull();
        if (t == null) return null;
        Target g = new Target();
        g.track = t;
        Clip c = timeline.selectedClip();
        if (mode == 2 && timeline.hasRange()) {
            g.from = timeline.selA; g.to = timeline.selB; g.label = "الجزء المحدد";
        } else if (mode == 1 && c != null) {
            g.from = c.start; g.to = c.end(); g.label = "المقطع المحدد"; g.wholeClip = true; g.clipId = c.id;
        } else {
            g.from = t.firstStart(); g.to = t.end(); g.label = "«" + t.name + "» كامل";
        }
        if (g.to <= g.from) return null;
        g.snapshot = t.copy();
        return g;
    }

    /** Peaks this close together let the wave picker zoom in to about half a second. */
    private static final int PEAK = SR / 200;

    /**
     * Overview peaks of a track (for the wave picker), computed in the background. When pauses is
     * given, the sound is measured for finding pauses in the same pass.
     */
    private void loadOverview(Track snapshot, long from, long to, WavePicker picker, PauseFinder pauses, Runnable done) {
        worker.execute(() -> {
            try {
                long len = to - from;
                float[] pk = new float[(int) ((len + PEAK - 1) / PEAK)];
                float[] buf = new float[65536];
                com.mohammed.audiostudio.audio.Mixer mixer = new com.mohammed.audiostudio.audio.Mixer(sources);
                for (long p = 0; p < len; p += buf.length) {
                    int n = (int) Math.min(buf.length, len - p);
                    java.util.Arrays.fill(buf, 0, n, 0f);
                    mixer.addTrack(snapshot, from + p, buf, n, 1f);
                    if (pauses != null) pauses.add(buf, n);
                    for (int i = 0; i < n; i++) {
                        int b = (int) ((p + i) / PEAK);
                        float v = Math.abs(buf[i]);
                        if (v > pk[b]) pk[b] = v;
                    }
                }
                runOnUiThread(() -> { picker.setData(pk, PEAK, len); if (done != null) done.run(); });
            } catch (Throwable e) {
                runOnUiThread(() -> picker.setMessage("ما قدرت أقرأ الصوت"));
            }
        });
    }

    /** The wave picker with its zoom buttons. extra = one more button at the end of the row, or null. */
    private LinearLayout addWave(LinearLayout box, WavePicker picker, View extra) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 178));
        lp.topMargin = Theme.dp(this, 6);
        box.addView(picker, lp);
        LinearLayout row = WaveTools.row(this);
        WaveTools.add(row, WaveTools.icon(this, Icons.MINUS, "تصغير الموجة", () -> picker.zoom(0.5f)));
        WaveTools.add(row, WaveTools.icon(this, Icons.PLUS, "تكبير الموجة", () -> picker.zoom(2f)));
        row.addView(WaveTools.word(this, "الكل", picker::showAll));
        if (extra != null) { WaveTools.space(row); row.addView(extra); }
        box.addView(row);
        return row;
    }

    /** Quietest 1.5 s of the recording that is not digital silence (relative position), or null. */
    private long[] quietestPart(Track snapshot, long from, long to) {
        long len = Math.min(to - from, 120L * SR);
        float[] x = FxRunner.render(snapshot, from, (int) len, sources);
        int f = SR / 20, win = 30;
        int frames = x.length / f;
        if (frames < win) return frames > 2 ? new long[]{0, (long) frames * f} : null;
        double[] e = new double[frames];
        for (int i = 0; i < frames; i++) {
            double s = 0;
            for (int k = i * f; k < (i + 1) * f; k++) s += x[k] * x[k];
            e[i] = s / f;
        }
        double best = Double.MAX_VALUE;
        int at = -1;
        for (int i = 0; i + win <= frames; i++) {
            double sum = 0;
            boolean silent = false;
            for (int k = i; k < i + win; k++) { sum += e[k]; if (e[k] < 1e-12) silent = true; }
            if (!silent && sum < best) { best = sum; at = i; }
        }
        if (at < 0) return null;
        return new long[]{(long) at * f, (long) (at + win) * f};
    }

    private static final int MAX_SAMPLES = 4;

    /** Remove steady noise: mark where the noise is on the whole recording, then clean everything. */
    private void noisePrintDialog() {
        Track t = selTrack();
        if (t == null) return;
        final long from = t.firstStart(), to = t.end();
        if (to <= from) { Dialogs.toast(this, "المسار فاضي"); return; }
        final Track snap = t.copy();
        // The samples, relative to the start of the recording; one of them is being edited.
        final List<long[]> parts = new ArrayList<>();
        final int[] cur = {0};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Theme.text(this, "١) مكان الضجة", 15, Theme.TEXT, true));
        box.addView(Dialogs.note(this, "حددت لك أهدى مكان. اسحب المقبضين تكبّر العينة أو تصغّرها، واسحبها من وسطها تنقلها، أو اضغط على أي مكان ثاني. كبّر الموجة بإصبعين."));
        WavePicker picker = new WavePicker(this);
        TextView info = Theme.text(this, "", 12.5f, Theme.TEXT2, false);
        info.setPadding(0, Theme.dp(this, 8), 0, 0);

        IconButton loop = WaveTools.icon(this, Icons.PLAY, "اسمع العينة", null);
        final boolean[] looping = {false};
        final Runnable[] follow = new Runnable[1];
        follow[0] = () -> {
            if (looping[0] && !preview.isRepeating()) looping[0] = false;
            loop.icon(looping[0] ? Icons.STOP : Icons.PLAY);
            picker.setHead(looping[0] ? picker.start() + preview.position() : -1);
            if (looping[0]) loop.postDelayed(follow[0], 40);
        };
        Runnable startLoop = () -> {
            if (picker.start() < 0) return;
            stopPreview();
            int n = (int) Math.min(picker.end() - picker.start(), 10L * SR);
            preview.repeat(FxRunner.render(snap, from + picker.start(), n, sources));
            looping[0] = true;
            loop.removeCallbacks(follow[0]);
            follow[0].run();
        };
        loop.setOnClickListener(v -> {
            if (looping[0]) { looping[0] = false; preview.stop(); follow[0].run(); }
            else startLoop.run();
        });
        LinearLayout listen = new LinearLayout(this);
        listen.setGravity(Gravity.CENTER_VERTICAL);
        listen.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        listen.addView(Theme.text(this, "اسمعها", 12.5f, Theme.TEXT2, false));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(Theme.dp(this, 44), Theme.dp(this, 44));
        llp.setMarginStart(Theme.dp(this, 8));
        listen.addView(loop, llp);
        LinearLayout tools = addWave(box, picker, listen);
        tools.addView(WaveTools.word(this, "العينة", picker::showPart), 2);

        final int[] serial = {0};
        Runnable check = () -> {
            if (picker.start() < 0) return;
            long a = picker.start(), b = picker.end();
            while (parts.size() <= cur[0]) parts.add(null);
            parts.set(cur[0], new long[]{a, b});
            if (b - a < SR / 4) {
                info.setTextColor(Theme.AMBER);
                info.setText("العينة قصيرة مرة. خلّها ربع ثانية على الأقل، والأفضل ثانية.");
                serial[0]++;
                return;
            }
            final int mine = ++serial[0];
            worker.execute(() -> {
                float[] x = FxRunner.render(snap, from + a, (int) Math.min(b - a, 20L * SR), sources);
                NoiseReduce.Profile pr = NoiseReduce.learn(x);
                runOnUiThread(() -> {
                    if (mine != serial[0]) return;
                    boolean mixed = pr != null && pr.dropped > 0.12f;
                    info.setTextColor(pr == null || mixed ? Theme.AMBER : Theme.TEXT2);
                    info.setText(pr == null ? "هالمكان صامت تمامًا، ما فيه ضجة أتعلم منها. اختر مكان ثاني."
                            : mixed ? "⚠ شكل العينة فيها كلام أو حركة. تجاهلت هالجزء منها، بس الأفضل تنقلها لمكان فيه الضجة لحالها."
                            : "✓ العينة نظيفة. مستوى الضجة " + Math.round(pr.levelDb()) + " dB");
                });
            });
        };
        Runnable changed = () -> { check.run(); if (looping[0]) startLoop.run(); };
        box.addView(WaveTools.edges(this, picker, changed));
        box.addView(info);

        // Several samples, for noise that changes (the fan goes on, a window opens).
        LinearLayout which = WaveTools.row(this);
        which.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        final Runnable[] draw = new Runnable[1];
        draw[0] = () -> {
            which.removeAllViews();
            List<long[]> rest = new ArrayList<>();
            for (int i = 0; i < parts.size(); i++) if (i != cur[0] && parts.get(i) != null) rest.add(parts.get(i));
            picker.setOthers(rest);
            if (parts.size() > 1) {
                String[] names = new String[parts.size()];
                for (int i = 0; i < names.length; i++) names[i] = (names.length > 2 ? "" : "عينة ") + (i + 1);
                which.addView(Dialogs.chips(this, names, cur[0], i -> {
                    if (i == cur[0]) { picker.showPart(); return; }
                    cur[0] = i;
                    picker.setRange(parts.get(i)[0], parts.get(i)[1]);
                    draw[0].run();
                    changed.run();
                }));
                WaveTools.add(which, WaveTools.icon(this, Icons.DELETE, "احذف العينة المحددة", () -> {
                    parts.remove(cur[0]);
                    cur[0] = Math.max(0, cur[0] - 1);
                    picker.setRange(parts.get(cur[0])[0], parts.get(cur[0])[1]);
                    draw[0].run();
                    changed.run();
                }));
            }
            if (parts.size() < MAX_SAMPLES) which.addView(WaveTools.word(this, parts.size() > 1 ? "+ عينة" : "+ عينة ثانية (إذا الضجة تتغير)", () -> {
                if (picker.start() < 0) return;
                long n = picker.end() - picker.start(), total = to - from;
                parts.set(cur[0], new long[]{picker.start(), picker.end()});
                cur[0] = parts.size();
                // Put it where the user is looking, or half a recording away when that is taken.
                long at = picker.zoomedIn() ? picker.end() + n : (picker.start() + total / 2) % total;
                at = Math.max(0, Math.min(total - n, at));
                parts.add(new long[]{at, at + n});
                picker.setRange(at, at + n);
                draw[0].run();
                changed.run();
                Dialogs.toast(this, "انقل العينة الجديدة لمكان الضجة الثانية");
            }));
        };
        picker.setListener((a, b) -> { changed.run(); if (which.getChildCount() == 0) draw[0].run(); });
        box.addView(which);

        loadOverview(snap, from, to, picker, null, () -> worker.execute(() -> {
            long[] q = quietestPart(snap, from, to);
            runOnUiThread(() -> {
                if (picker.start() >= 0) return;   // already chosen by hand
                if (q == null) { info.setText("اضغط على مكان فيه الضجة بدون كلام."); return; }
                picker.setRange(q[0], q[1]);
                check.run();
                draw[0].run();
            });
        }));

        TextView step2 = Theme.text(this, "٢) الإزالة", 15, Theme.TEXT, true);
        step2.setPadding(0, Theme.dp(this, 16), 0, Theme.dp(this, 8));
        box.addView(step2);
        final boolean[] both = {false};
        Dialogs.Slider amount = new Dialogs.Slider(this, "مقدار الإزالة", 3, 40, 37, 22, v -> Math.round(v) + " dB");
        Dialogs.Slider protect = new Dialogs.Slider(this, "حماية الصوت وقت الكلام", 0, 100, 20, 30, v -> Math.round(v) + "%");
        Dialogs.Slider share = new Dialogs.Slider(this, "نسبة الذكاء الاصطناعي", 10, 100, 18, 70, v -> Math.round(v) + "%");
        share.view.setVisibility(View.GONE);
        box.addView(Dialogs.chips(this, new String[]{"بالعينة", "العينة + الذكاء الاصطناعي"}, 0, i -> {
            both[0] = i == 1;
            share.view.setVisibility(both[0] ? View.VISIBLE : View.GONE);
        }));
        box.addView(amount.view);
        box.addView(protect.view);
        box.addView(share.view);
        box.addView(Dialogs.note(this, "الحماية تخفف الإزالة وأنت تتكلم: إذا تسمع الضجة تحت كلامك نزّلها، وإذا صوتك تأثر ارفعها. واضغط «اللي انشال»: لو سمعت كلامك فيه يعني الإزالة قوية."));

        final NoiseReduce.Profile[][] used = {null};
        // The samples are read here (on the screen's thread), the work happens later.
        Supplier<Job> job = () -> {
            List<NoiseReduce.Profile> found = new ArrayList<>();
            for (int i = 0; i < Math.max(1, parts.size()); i++) {
                long[] q = i == cur[0] && picker.start() >= 0 ? new long[]{picker.start(), picker.end()} : i < parts.size() ? parts.get(i) : null;
                if (q == null || q[1] - q[0] < SR / 10) continue;
                NoiseReduce.Profile pr = NoiseReduce.learn(FxRunner.render(snap, from + q[0], (int) Math.min(q[1] - q[0], 20L * SR), sources));
                if (pr != null) found.add(pr);
            }
            if (found.isEmpty()) { Dialogs.toast(this, "حدد مكان فيه الضجة أول"); return null; }
            final NoiseReduce.Profile[] all = found.toArray(new NoiseReduce.Profile[0]);
            used[0] = all;
            final float am = amount.get(), pt = protect.get() / 100f, sh = share.get() / 100f;
            final boolean ai = both[0];
            return stream(() -> ai ? new Blend(new DeepFilter(loadDenoiseModel(), 1f, threads()), NoiseReduce.of(all, am, pt, SR), sh)
                    : NoiseReduce.of(all, am, pt, SR));
        };
        Target whole = new Target();
        whole.track = t; whole.snapshot = snap; whole.from = from; whole.to = to; whole.label = "«" + t.name + "» كامل";
        whole.listenAt = () -> picker.zoomedIn() ? from + picker.visibleStart() : null;
        TextView pstatus = Theme.text(this, "", 12.5f, Theme.TEXT2, false);
        View bar = previewBar(whole, job, pstatus, true);
        Dialogs.dock(this, "إزالة الضوضاء", pstatus, box, bar, "تطبيق", () -> {
            Job j = job.get();
            if (j == null) return;
            // Kept with the project for "channel chain".
            project.noiseProfile = used[0][0].db;
            project.noiseMore.clear();
            for (int i = 1; i < used[0].length; i++) project.noiseMore.add(used[0][i].db);
            apply(whole, "أشيل الضوضاء من التسجيل كله…", j);
        }, null, null, 0.56f).setOnDismissListener(d -> { looping[0] = false; stopPreview(); });
    }

    // ---- echo and reverb

    private void spaceDialog() {
        Target g = target();
        if (g == null) return;
        LinearLayout box = box(g);
        final int[] kind = {0};
        Dialogs.Slider mix = new Dialogs.Slider(this, "المقدار", 0, 100, 100, 35, v -> Math.round(v) + "%");
        Dialogs.Slider size = new Dialogs.Slider(this, "الحجم / الطول", 0, 100, 100, 50, v -> Math.round(v) + "%");
        box.addView(Dialogs.chips(this, new String[]{"صدى", "غرفة", "قاعة"}, 0, i -> {
            kind[0] = i;
            size.set(i == 0 ? 50 : i == 1 ? 25 : 85);
            mix.set(i == 0 ? 35 : i == 1 ? 25 : 35);
        }));
        box.addView(mix.view);
        box.addView(size.view);
        box.addView(Dialogs.note(this, "«صدى» يكرر الصوت، و«غرفة» و«قاعة» تعطي إحساس المكان. لو بعد الجزء فراغ في المسار، ذيل الصدى يكمل فيه."));
        // Let the tail ring out into empty space after the target, if there is any.
        final long tail = 3L * SR;
        boolean freeAfter = true;
        for (Clip c : g.track.clips) if (c.start < g.to + tail && c.end() > g.to) freeAfter = false;
        if (freeAfter) g.to += tail;
        showFx("صدى وريفيرب", box, g, () -> stream(() -> {
            float m = mix.get() / 100f, sz = size.get() / 100f;
            if (kind[0] == 0) return new Space.Echo(SR, 120f + 480f * sz, 0.2f + 0.5f * sz, m);
            return new Space.Reverb(SR, kind[0] == 1 ? sz * 0.5f : 0.5f + sz * 0.5f, m);
        }), "جاري إضافة الصدى…", null);
    }

    // ---- room echo

    private void dereverbDialog() {
        Target g = target();
        if (g == null) return;
        LinearLayout box = box(g);
        Dialogs.Slider strength = new Dialogs.Slider(this, "القوة", 0, 100, 100, 60, v -> Math.round(v) + "%");
        box.addView(strength.view);
        box.addView(Dialogs.note(this, "يخفف ذيل الصدى بعد الكلمات. مفيد للغرف الفاضية. لو الصوت صار «ناشف» زيادة نزّل القوة."));
        showFx("إزالة صدى الغرفة", box, g, () -> stream(() -> new DeReverb(SR, strength.get() / 100f)),
                "جاري إزالة الصدى…", null);
    }

    // ---- channel chain

    private void chainDialog() {
        Target g = target();
        if (g == null) return;
        ChainConfig cfg = ChainConfig.fromJson(prefs.chain());
        LinearLayout box = box(g);
        Switch dn = styledSwitch("1. إزالة الضوضاء", cfg.denoise);
        Switch dnPrint = styledSwitch("استخدم عينة الضوضاء بدل الذكاء الاصطناعي", cfg.denoiseUsePrint && project.noiseProfile != null);
        dnPrint.setEnabled(project.noiseProfile != null);
        Dialogs.Slider dnS = new Dialogs.Slider(this, "القوة", 0, 100, 100, cfg.denoiseStrength * 100, v -> Math.round(v) + "%");
        Switch dr = styledSwitch("2. إزالة صدى الغرفة", cfg.dereverb);
        Dialogs.Slider drS = new Dialogs.Slider(this, "القوة", 0, 100, 100, cfg.dereverbStrength * 100, v -> Math.round(v) + "%");
        Switch si = styledSwitch("3. إزالة الصمت", cfg.silence);
        Dialogs.Slider siMin = new Dialogs.Slider(this, "أي فراغ أطول من", 0.3f, 3f, 27, cfg.silenceMin, v -> fmtSec(v));
        Dialogs.Slider siKeep = new Dialogs.Slider(this, "خلّه بطول", 0.1f, 1f, 18, cfg.silenceKeep, v -> fmtSec(v));
        Switch de = styledSwitch("4. مزيل الصفير", cfg.deess);
        Dialogs.Slider deS = new Dialogs.Slider(this, "القوة", 0, 100, 100, cfg.deessStrength * 100, v -> Math.round(v) + "%");
        Switch vo = styledSwitch("5. مغيّر الهوية (بإعدادات المشروع)", cfg.voice);
        Switch bc = styledSwitch("6. صوت إذاعي", cfg.broadcast);
        Dialogs.Slider bcS = new Dialogs.Slider(this, "القوة", 0, 100, 100, cfg.broadcastAmount * 100, v -> Math.round(v) + "%");
        Switch no = styledSwitch("7. توحيد المستوى", cfg.normalize);
        final int[] nm = {cfg.normalizeMode};
        View nmChips = Dialogs.chips(this, new String[]{"‎−16 LUFS", "‎−14 LUFS"}, nm[0], i -> nm[0] = i);
        View[] rows = {dn, dnS.view, dnPrint, dr, drS.view, si, siMin.view, siKeep.view, de, deS.view, vo, bc, bcS.view, no, nmChips};
        for (View v : rows) box.addView(v);
        box.addView(Dialogs.note(this, "الترتيب ثابت ومدروس. الإعدادات تنحفظ وتصير «سلسلة قناتك» لكل مرة، والتطبيق كله ينتراجع بضغطة ↶."));
        Runnable read = () -> {
            cfg.denoise = dn.isChecked(); cfg.denoiseStrength = dnS.get() / 100f;
            cfg.denoiseUsePrint = dnPrint.isChecked();
            cfg.dereverb = dr.isChecked(); cfg.dereverbStrength = drS.get() / 100f;
            cfg.silence = si.isChecked(); cfg.silenceMin = siMin.get(); cfg.silenceKeep = siKeep.get();
            cfg.deess = de.isChecked(); cfg.deessStrength = deS.get() / 100f;
            cfg.voice = vo.isChecked();
            cfg.broadcast = bc.isChecked(); cfg.broadcastAmount = bcS.get() / 100f;
            cfg.normalize = no.isChecked(); cfg.normalizeMode = nm[0];
            prefs.chain(cfg.toJson());
        };
        final Dialog[] d = new Dialog[1];
        d[0] = toolPanel = Dialogs.dock(this, "سلسلة القناة", null, box, null, "طبّق الحين", () -> {
            read.run();
            if (cfg.steps() == 0) { Dialogs.toast(this, "شغّل أداة وحدة على الأقل"); return; }
            if (cfg.silence) videoGuard("«إزالة الصمت» في السلسلة", null, () -> runChain(g, cfg));
            else runChain(g, cfg);
        }, "حفظ بس", () -> { read.run(); d[0].dismiss(); Dialogs.toast(this, "انحفظت السلسلة"); });
    }

    /** Run the chain on a private copy of the track, then swap it in as one undo step. */
    private void runChain(Target g, ChainConfig cfg) {
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(this, "سلسلة القناة…", () -> cancelled.set(true));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final VoiceIdentity.Params vp = new VoiceIdentity.Params();
        vp.pitch = project.voicePitch; vp.formant = project.voiceFormant; vp.variation = project.voiceVariation;
        vp.tilt = project.voiceTilt; vp.seed = project.voiceSeed;
        final NoiseReduce.Profile[] printForChain = project.noiseProfile == null ? null : new NoiseReduce.Profile[1 + project.noiseMore.size()];
        if (printForChain != null) for (int i = 0; i < printForChain.length; i++)
            printForChain[i] = new NoiseReduce.Profile((i == 0 ? project.noiseProfile : project.noiseMore.get(i - 1)).clone());
        worker.execute(() -> {
            Track work = g.snapshot.copy();
            final List<long[]> cuts = new ArrayList<>();
            long from = g.from, to = g.to;
            String err = null;
            int total = cfg.steps(), done = 0;
            try {
                if (cfg.denoise && cfg.denoiseUsePrint && printForChain != null) {
                    to = step(work, from, to, NoiseReduce.of(printForChain, 6f + 18f * cfg.denoiseStrength, 0.3f, SR), card, cancelled, done++, total);
                } else if (cfg.denoise) {
                    final DeepFilter f = new DeepFilter(loadDenoiseModel(), cfg.denoiseStrength, threads());
                    try { to = step(work, from, to, f, card, cancelled, done++, total); } finally { f.close(); }
                }
                if (cfg.dereverb) to = step(work, from, to, new DeReverb(SR, cfg.dereverbStrength), card, cancelled, done++, total);
                if (cfg.silence) {
                    final int k = done++;
                    PauseFinder pf = FxRunner.measurePauses(work, from, to, sources,
                            f -> { card.update((k + f) / total); return !cancelled.get(); });
                    cuts.addAll(FxRunner.pauseCuts(pf, from, pf.autoThresholdDb(), cfg.silenceMin, cfg.silenceKeep, true));
                    for (int i = cuts.size() - 1; i >= 0; i--) {
                        Edits.rippleDeleteTrack(work, cuts.get(i)[0], cuts.get(i)[1]);
                        to -= cuts.get(i)[1] - cuts.get(i)[0];
                    }
                    // Leave one clip, not many pieces, even when no other step follows.
                    if (Edits.countIn(work, from, to) > 1) FxRunner.join(work, from, to, sources, f -> !cancelled.get());
                }
                if (cfg.deess) {
                    float[] sample = FxRunner.render(work, from, (int) Math.min(to - from, 30L * SR), sources);
                    float thr = Dynamics.DeEsser.suggestThreshold(sample, SR, 5500f) - 2f - 8f * cfg.deessStrength;
                    to = step(work, from, to, new Dynamics.DeEsser(SR, 5500f, thr, 3f + 9f * cfg.deessStrength), card, cancelled, done++, total);
                }
                if (cfg.voice) {
                    final int k = done++;
                    String src = FxRunner.processOffline(work, from, to, new VoiceIdentity(SR, vp), sources,
                            f -> { card.update((k + f) / total); return !cancelled.get(); });
                    FxRunner.replace(work, from, to, src);
                }
                if (cfg.broadcast) {
                    float[] sample = FxRunner.render(work, from, (int) Math.min(to - from, 30L * SR), sources);
                    to = step(work, from, to, Dynamics.broadcast(SR, cfg.broadcastAmount, sample), card, cancelled, done++, total);
                }
                if (cfg.normalize) {
                    Loudness.Meter meter = new Loudness.Meter(SR);
                    for (long p = from; p < to; p += 65536) {
                        float[] b = FxRunner.render(work, p, (int) Math.min(65536, to - p), sources);
                        meter.add(b, 0, b.length);
                    }
                    float lufs = meter.integrated();
                    if (lufs > -69f) {
                        float d = Math.max(-20f, Math.min(20f, (cfg.normalizeMode == 0 ? -16f : -14f) - lufs));
                        to = step(work, from, to, new Dynamics.Gain(d), card, cancelled, done++, total);
                    }
                }
            } catch (Progress.Cancelled e) {
                err = "";
            } catch (OutOfMemoryError e) {
                err = "الذاكرة ما كفت. جرّب على جزء أصغر.";
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String fe = err;
            final long newTo = to;
            runOnUiThread(() -> {
                card.dismiss();
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (fe != null) { if (!fe.isEmpty()) Dialogs.message(this, "ما زبطت", fe); return; }
                Track live = trackById(g.track.id);
                if (live == null) return;
                history.save(project);
                live.clips.clear();
                live.clips.addAll(work.clips);
                live.sort();
                Edits.followCuts(project, live, cuts);
                if (g.scope == RANGE) timeline.selB = newTo; else timeline.clearRange();
                timeline.selectedClipId = null;
                afterEdit(true);
                snack("خلصت السلسلة ✓");
            });
        });
    }

    /** One streaming step of the chain on the working track. Returns the (unchanged) end. */
    private long step(Track work, long from, long to, BlockFx fx, Dialogs.ProgressCard card, AtomicBoolean cancelled,
                      int index, int total) throws IOException {
        String src = FxRunner.process(work, from, to, FxRunner.defaultContext(), fx, sources,
                f -> { card.update((index + f) / total); return !cancelled.get(); });
        FxRunner.replace(work, from, to, src);
        return to;
    }

    // ---- sync calibration

    private void calibrate(Dialogs.Slider target) {
        if (engine.isBusy()) engine.stop();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(this, "أسمع النقرات… خلك هادي", () -> cancelled.set(true));
        worker.execute(() -> {
            float ms = -1;
            String err = null;
            try {
                ms = Calibrator.measure(this, f -> { card.update(f); return !cancelled.get(); });
            } catch (Progress.Cancelled e) {
                err = "";
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final float fm = ms;
            final String fe = err;
            runOnUiThread(() -> {
                card.dismiss();
                if (fe != null) { if (!fe.isEmpty()) Dialogs.message(this, "المعايرة ما زبطت", fe); return; }
                prefs.latencyMs(fm);
                target.set(fm);
                Dialogs.message(this, "تمت المعايرة ✓", "تأخير جوالك " + Math.round(fm) + " ms. التسجيلات على الإيقاع بتنضبط على هالأساس تلقائيًا.");
            });
        });
    }

    // ------------------------------------------------------------------ import

    private void pickImport() { pickAudio(REQ_IMPORT); }

    private void pickAudio(int request) {
        if (engine.isBusy()) engine.stop();
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, request);
        } catch (RuntimeException e) {
            Dialogs.message(this, "استيراد", "ما لقيت تطبيق لاختيار الملفات.");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_IMPORT && req != REQ_SFX || res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return;
        if (req == REQ_SFX) { addSfxFiles(uris); return; }
        if (uris.size() == 1) { runImport(uris, false); return; }
        final int[] choice = {0};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Dialogs.note(this, "اخترت " + uris.size() + " ملفات. وين أحطها؟"));
        box.addView(Dialogs.chips(this, new String[]{"ورا بعض في مسار واحد", "كل ملف بمسار"}, 0, i -> choice[0] = i));
        Dialogs.dock(this, "استيراد", null, box, null, "استيراد", () -> runImport(uris, choice[0] == 1), null, null);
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
        timeline.defaultZoom();
    }

    // ------------------------------------------------------------------ export

    private void exportDialog() {
        if (engine.isBusy()) engine.stop();
        if (project.duration() == 0) { Dialogs.toast(this, "ما فيه صوت للتصدير"); return; }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final boolean hasVideo = project.isVideo() && store.videoFile(project.id).exists();
        final boolean[] asVideo = {hasVideo};
        final boolean[] wav = {prefs.exportWav()};
        if (hasVideo) {
            box.addView(Dialogs.note(this, "وش تبي تحفظ؟"));
            box.addView(Dialogs.chips(this, new String[]{"🎬 الفيديو بالصوت الجديد", "الصوت بس"}, 0, i -> asVideo[0] = i == 0));
        }
        box.addView(Dialogs.note(this, hasVideo ? "صيغة الصوت (لو اخترت «الصوت بس»)" : "الصيغة"));
        box.addView(Dialogs.chips(this, new String[]{"M4A (لليوتيوب والجوال)", "WAV (جودة كاملة)"}, wav[0] ? 1 : 0, i -> wav[0] = i == 1));
        final boolean[] range = {false};
        if (timeline.hasRange() && !hasVideo) {
            box.addView(Dialogs.note(this, "الجزء"));
            box.addView(Dialogs.chips(this, new String[]{"المشروع كامل", "الجزء المحدد فقط"}, 0, i -> range[0] = i == 1));
        }
        Switch loud = styledSwitch("توحيد الصوت لليوتيوب (‎−14 LUFS)", prefs.exportLoud());
        box.addView(loud);
        box.addView(Dialogs.note(this, hasVideo
                ? "يخلي مستوى صوتك مثل فيديوهات يوتيوب، بدون تشويه. الفيديو ينحفظ في الاستديو (Movies/AudioStudio) بنفس جودة الصورة، والصوت في Music/AudioStudio."
                : "يخلي مستوى صوتك مثل فيديوهات يوتيوب، بدون تشويه. الملف ينحفظ في مجلد Music/AudioStudio."));
        Dialogs.dock(this, "تصدير", null, box, null, "تصدير", () -> {
            prefs.exportWav(wav[0]);
            prefs.exportLoud(loud.isChecked());
            if (asVideo[0]) { runExport(0, project.videoLength, null, loud.isChecked() ? -14f : Float.NaN); return; }
            long from = range[0] ? timeline.selA : 0;
            long to = range[0] ? timeline.selB : project.duration();
            runExport(from, to, wav[0] ? Exporter.Format.WAV : Exporter.Format.M4A, loud.isChecked() ? -14f : Float.NaN);
        }, null, null);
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
                Progress pr = f -> {
                    card.update(f);
                    return !cancelled.get();
                };
                r = fmt == null
                        ? Exporter.exportVideo(this, snapshot, sources, store.videoFile(project.id), project.videoLength, project.name, lufs, pr)
                        : Exporter.export(this, snapshot, sources, from, to, project.name, fmt, lufs, pr);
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
                String msg = (fmt == null ? "انحفظ في الاستديو (Movies/AudioStudio) باسم:\n" : "انحفظ في Music/AudioStudio باسم:\n") + fr.name;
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
        s.setType(r.name.endsWith(".wav") ? "audio/x-wav" : r.name.endsWith(".mp4") ? "video/mp4" : "audio/mp4");
        s.putExtra(Intent.EXTRA_STREAM, r.uri);
        s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(s, "مشاركة")); } catch (RuntimeException ignored) { }
    }

    // ------------------------------------------------------------------ microphone

    /** Inputs that can be chosen, first entry is automatic (id 0). */
    private List<AudioDeviceInfo> inputs() {
        List<AudioDeviceInfo> list = new ArrayList<>();
        AudioManager am = getSystemService(AudioManager.class);
        if (am != null) for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS))
            if (deviceName(d) != null) list.add(d);
        return list;
    }

    /** The microphone that will be (or is being) used. */
    private String currentMicName() {
        if (engine.state() == AudioEngine.State.RECORDING) {
            AudioDeviceInfo r = engine.routedInput();
            if (r != null && deviceName(r) != null) return deviceName(r);
        }
        AudioDeviceInfo chosen = findInputDevice();
        if (chosen != null && deviceName(chosen) != null) return deviceName(chosen);
        // Automatic: same rule as findInputDevice().
        AudioDeviceInfo best = findInputDevice();
        return best != null && deviceName(best) != null ? deviceName(best) : "مايك الجوال";
    }

    private void updateMicChip() {
        if (micText == null) return;
        boolean rec = engine.state() == AudioEngine.State.RECORDING;
        String name = currentMicName();
        micText.setText((rec ? "يسجّل من " : "") + name);
        micText.setTextColor(rec ? Theme.RED : Theme.TEXT2);
        micIcon.color(rec ? Theme.RED : Theme.TEXT2);
    }

    private void micSheet() {
        if (engine.state() == AudioEngine.State.RECORDING) {
            Dialogs.toast(this, "تقدر تغيّر المايك بعد ما توقف التسجيل");
            return;
        }
        List<Dialogs.Item> items = new ArrayList<>();
        items.add(new Dialogs.Item(Icons.MIC, prefs.inputDevice() == 0 ? Theme.ACCENT : Theme.TEXT2, "تلقائي",
                "مايك USB إذا موصّل، وإلا مايك الجوال (حتى لو لابس سماعة)", () -> { prefs.inputDevice(0); updateMicChip(); }));
        for (AudioDeviceInfo d : inputs()) {
            final int id = d.getId();
            items.add(new Dialogs.Item(Icons.MIC, prefs.inputDevice() == id ? Theme.ACCENT : Theme.TEXT2, deviceName(d), null,
                    () -> { prefs.inputDevice(id); updateMicChip(); }));
        }
        Dialogs.sheet(this, "اختر المايك", items);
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
        box.addView(Dialogs.note(this, "استخدم سماعة عشان الصوت ما يدخل المايك. (مشاريع الإيقاع تشغّلها دايمًا.)"));
        final int[] cdVoice = {prefs.countdown(false)}, cdBeat = {prefs.countdown(true)};
        int[] opts = {0, 3, 5};
        box.addView(Dialogs.note(this, "عدّ تنازلي قبل التسجيل"));
        box.addView(Dialogs.chips(this, new String[]{"بدون", "3 ث", "5 ث"}, java.util.Arrays.binarySearch(opts, cdVoice[0]) < 0 ? 0 : java.util.Arrays.binarySearch(opts, cdVoice[0]), i -> cdVoice[0] = opts[i]));
        box.addView(Dialogs.note(this, "عدّ تنازلي في مشاريع الإيقاع"));
        box.addView(Dialogs.chips(this, new String[]{"بدون", "3 ث", "5 ث"}, java.util.Arrays.binarySearch(opts, cdBeat[0]) < 0 ? 1 : java.util.Arrays.binarySearch(opts, cdBeat[0]), i -> cdBeat[0] = opts[i]));
        box.addView(Dialogs.note(this, "تزامن التسجيل مع الإيقاع"));
        Dialogs.Slider lat = new Dialogs.Slider(this, "تأخير الجوال", 0, 500, 500, prefs.latencyMs(), v -> Math.round(v) + " ms");
        box.addView(lat.view);
        box.addView(Dialogs.button(this, "معايرة تلقائية", false, () -> calibrate(lat)));
        box.addView(Dialogs.note(this, (prefs.latencyMeasured() ? "تم القياس. " : "ما انقاس للحين. ")
                + "المعايرة تشغّل نقرات وتسمعها بالمايك. سوّها بنفس السماعة اللي تسجّل فيها: شغّلها وقرّب سماعة الأذن من مايك الجوال (لا تلبسها)، وخلك في مكان هادي."));
        Dialogs.dock(this, "الإعدادات", null, box, null, "حفظ", () -> {
            prefs.micMode(mic[0]);
            prefs.inputDevice(idsList.get(dev[0]));
            prefs.replaceToEnd(replace.isChecked());
            prefs.playOthers(others.isChecked());
            prefs.countdown(false, cdVoice[0]);
            prefs.countdown(true, cdBeat[0]);
            if (Math.abs(lat.get() - prefs.latencyMs()) > 0.5f || !prefs.latencyMeasured()) {
                if (Math.abs(lat.get() - prefs.latencyMs()) > 0.5f) prefs.latencyMs(lat.get());
            }
            updateMicChip();
        }, null, null);
    }

    private static String deviceName(AudioDeviceInfo d) {
        CharSequence pn = d.getProductName();
        String product = pn == null ? "" : pn.toString().trim();
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return "مايك الجوال";
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_ACCESSORY: return product.isEmpty() ? "مايك USB" : "USB: " + product;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "سماعة سلكية";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return product.isEmpty() ? "بلوتوث" : "بلوتوث: " + product;
            default:
                if (Build.VERSION.SDK_INT >= 31 && d.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET)
                    return product.isEmpty() ? "بلوتوث" : "بلوتوث: " + product;
                return null;
        }
    }
}
