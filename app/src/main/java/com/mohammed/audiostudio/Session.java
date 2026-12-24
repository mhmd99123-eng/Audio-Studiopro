package com.mohammed.audiostudio;

import android.content.Context;

import com.mohammed.audiostudio.audio.AudioEngine;
import com.mohammed.audiostudio.audio.ProjectStore;
import com.mohammed.audiostudio.audio.Sources;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Edits;
import com.mohammed.audiostudio.model.History;
import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;
import com.mohammed.audiostudio.ui.Prefs;

import java.io.IOException;

/**
 * The open project with its audio engine. Lives in the process, not in the screen, so a
 * recording keeps going when the app is in the background or the editor screen is closed.
 */
public final class Session {
    private static Session current;

    public final Project project;
    public final Sources sources;
    public final AudioEngine engine;
    public final History history = new History();
    private final ProjectStore store;
    private final Prefs prefs;
    private int screens;
    /** Called on the main thread after a take was placed (screen refresh). */
    public Runnable onTakeCommitted;
    /** Set when the last commit replaced old audio after the take. */
    public boolean lastCommitRemovedAfter;
    /** Takes kept by the last recording on a part (0 = it was a normal recording). */
    public int lastPunchTakes;
    /** The clip that the last recording on a part made. */
    public String lastPunchClipId;
    /** Copied audio (clips relative to the copy start), for paste within this project. */
    public java.util.List<Clip> clipboard;

    private Session(Context c, ProjectStore store, Project p) {
        this.store = store;
        this.project = p;
        this.prefs = new Prefs(c);
        sources = new Sources(store.sourcesDir(p.id), new java.io.File(c.getFilesDir(), "beats"));
        engine = new AudioEngine(sources);
        engine.setOrphanHandler(this::commit);
        engine.projectChanged(p);
    }

    public static synchronized Session current() { return current; }

    /** Open (or reuse) the session for a project. Returns null if the project is missing. */
    public static synchronized Session open(Context c, String id) {
        if (current != null && current.project.id.equals(id)) return current;
        if (current != null && current.engine.state() == AudioEngine.State.RECORDING) {
            // Another project is still recording: finish it first.
            current.stopAndCommit();
        }
        if (current != null) current.close();
        ProjectStore store = new ProjectStore(c.getFilesDir());
        Project p;
        try {
            p = store.load(id);
        } catch (Exception e) {
            p = null;
        }
        if (p == null) return null;
        current = new Session(c.getApplicationContext(), store, p);
        return current;
    }

    public synchronized void attach() { screens++; }

    /** The editor screen went away. Close unless a recording is still running. */
    public void detach() {
        synchronized (Session.class) {
            screens = Math.max(0, screens - 1);
            if (screens == 0 && engine.state() != AudioEngine.State.RECORDING) close();
        }
    }

    public boolean hasScreen() { return screens > 0; }

    public void save() {
        try { store.save(project); } catch (IOException ignored) { }
    }

    /** Stop recording (from the notification or the screen) and keep the take. */
    public void stopAndCommit() {
        if (engine.state() == AudioEngine.State.RECORDING) commit(engine.stop());
        else engine.stop();
    }

    /** Put a finished take on its track. */
    public void commit(AudioEngine.Take take) {
        lastCommitRemovedAfter = false;
        lastPunchTakes = 0;
        lastPunchClipId = null;
        if (take != null && take.punchFrom >= 0) {
            Track t = null;
            for (Track x : project.tracks) if (x.id.equals(take.trackId)) t = x;
            if (t != null) commitPunch(t, take);
        } else if (take != null) {
            Track t = null;
            for (Track x : project.tracks) if (x.id.equals(take.trackId)) t = x;
            if (t != null) {
                history.save(project);
                Clip c = new Clip();
                c.id = Ids.next();
                c.src = take.sourceId;
                c.srcStart = 0;
                c.start = take.start;
                c.length = take.length;
                if (take.withPlayback) {
                    // What you hear reaches the file late: move the take earlier by the measured delay.
                    long lat = Math.max(0, Math.round(prefs.latencyMs() * Project.SAMPLE_RATE / 1000.0));
                    long shift = Math.min(lat, c.length - Edits.MIN_LENGTH);
                    if (shift > 0) {
                        long newStart = c.start - shift;
                        if (newStart < 0) { c.srcStart = -newStart; newStart = 0; }
                        c.start = newStart;
                        c.length -= c.srcStart;
                    }
                }
                c.fadeIn = Edits.EDGE_FADE;
                c.fadeOut = Edits.EDGE_FADE;
                c.clampFades();
                if (prefs.replaceToEnd()) {
                    for (Clip o : t.clips) if (o.end() > c.end()) { lastCommitRemovedAfter = true; break; }
                    Edits.carve(t, c.start, Long.MAX_VALUE / 4);
                    t.clips.add(c);
                    t.sort();
                } else {
                    Edits.insertOverwrite(t, c);
                }
                engine.projectChanged(project);
                save();
            }
        }
        Runnable r = onTakeCommitted;
        if (r != null) r.run();
        synchronized (Session.class) {
            if (screens == 0) close();
        }
    }

    /**
     * A recording on a part: what you sang over [from, to) replaces only that part. Looped, every
     * full pass is a take; the last one plays and the others stay on the clip to choose from.
     */
    private void commitPunch(Track t, AudioEngine.Take take) {
        long lat = take.withPlayback ? Math.max(0, Math.round(prefs.latencyMs() * Project.SAMPLE_RATE / 1000.0)) : 0;
        java.util.List<Clip> takes = Edits.partTakes(take.sourceId, take.punchFrom, take.punchTo, take.length, take.loop, lat);
        if (takes.isEmpty()) return;
        history.save(project);
        Clip c = takes.get(takes.size() - 1);
        for (int i = 0; i < takes.size() - 1; i++) {
            Clip o = takes.get(i);
            Clip.Alt a = new Clip.Alt();
            a.src = o.src; a.base = c.src; a.delta = o.srcStart - c.srcStart; a.no = o.takeNo;
            if (c.alts == null) c.alts = new java.util.ArrayList<>();
            c.alts.add(a);
        }
        Edits.insertOverwrite(t, c);
        lastPunchTakes = takes.size();
        lastPunchClipId = c.id;
        engine.projectChanged(project);
        save();
    }

    private void close() {
        if (current == this) current = null;
        engine.release();
        save();
        final Sources s = sources;
        final java.util.Set<String> keep = project.usedSources();
        new Thread(() -> { s.deleteUnused(keep); s.shutdown(); }, "cleanup").start();
    }
}
