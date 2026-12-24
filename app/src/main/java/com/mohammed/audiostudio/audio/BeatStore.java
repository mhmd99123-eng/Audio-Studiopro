package com.mohammed.audiostudio.audio;

import android.content.Context;
import android.net.Uri;

import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.dsp.Tempo;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The beat library: the beats that ship with the app plus the ones the user adds. Beats are
 * decoded once into files/beats and projects use them from there without copying.
 */
public final class BeatStore {
    public static final class Beat {
        public String id, name, asset;
        public long length, added;
        public float bpm;
        public boolean builtin;
        /** Shipped beat that has not been decoded yet. */
        public boolean pending;
    }

    private final File dir;
    private final Sources sources;

    public BeatStore(Context c) {
        dir = new File(c.getFilesDir(), "beats");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        sources = new Sources(dir);
    }

    public static File dir(Context c) { return new File(c.getFilesDir(), "beats"); }

    public Sources sources() { return sources; }

    /** Beats that ship inside the app (from assets/beats/beats.json). */
    private static List<Beat> builtins(Context c) {
        List<Beat> out = new ArrayList<>();
        try (java.io.InputStream in = c.getAssets().open("beats/beats.json")) {
            byte[] b = new byte[in.available() + 4096];
            int n = 0, r;
            while ((r = in.read(b, n, b.length - n)) > 0) n += r;
            JSONArray a = new JSONArray(new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Beat bt = new Beat();
                bt.id = o.getString("id");
                bt.name = o.optString("name", "إيقاع");
                bt.asset = o.getString("file");
                bt.bpm = (float) o.optDouble("bpm", 0);
                bt.builtin = true;
                out.add(bt);
            }
        } catch (Exception ignored) { }
        return out;
    }

    public List<Beat> list(Context c) {
        List<Beat> out = new ArrayList<>();
        // Built-ins first, in their order.
        for (Beat b : builtins(c)) {
            b.length = sources.length(b.id);
            b.pending = b.length == 0;
            Beat saved = readMeta(new File(dir, b.id + ".json"));
            if (saved != null && saved.name != null) b.name = saved.name;
            out.add(b);
        }
        List<Beat> user = new ArrayList<>();
        File[] files = dir.listFiles((d, n) -> n.endsWith(".json"));
        if (files != null) for (File f : files) {
            Beat b = readMeta(f);
            if (b == null || b.id.startsWith("builtin_")) continue;
            b.length = sources.length(b.id);
            if (b.length > 0) user.add(b);
        }
        Collections.sort(user, (a, b) -> Long.compare(b.added, a.added));
        out.addAll(user);
        return out;
    }

    private static Beat readMeta(File f) {
        if (!f.exists()) return null;
        try {
            JSONObject o = new JSONObject(ProjectStore.readText(f));
            Beat b = new Beat();
            b.id = o.getString("id");
            b.name = cleanName(o.optString("name", "إيقاع"));
            b.added = o.optLong("added");
            b.bpm = (float) o.optDouble("bpm", 0);
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    /** Decode shipped beats that are not ready yet. Safe to call often. */
    public void ensureBuiltins(Context c, Progress progress) {
        List<Beat> list = builtins(c);
        for (int i = 0; i < list.size(); i++) {
            Beat b = list.get(i);
            if (sources.length(b.id) > 0) continue;
            final int k = i;
            try {
                Importer.importAsset(c, b.asset, sources, b.id, f -> progress.update((k + f) / list.size()));
            } catch (Exception ignored) {
                //noinspection ResultOfMethodCallIgnored
                sources.file(b.id).delete();
            }
        }
    }

    public Beat add(Context ctx, Uri uri, Progress progress) throws Exception {
        String id = Importer.importUri(ctx, uri, sources, progress);
        Beat b = new Beat();
        b.id = id;
        b.name = cleanName(Importer.displayName(ctx, uri));
        b.added = System.currentTimeMillis();
        b.length = sources.length(id);
        // Tempo from the first minute.
        int n = (int) Math.min(b.length, 60L * Project.SAMPLE_RATE);
        float[] x = new float[n];
        sources.read(id, 0, x, 0, n);
        b.bpm = Math.round(Tempo.estimateBpm(x, Project.SAMPLE_RATE) * 10f) / 10f;
        save(b);
        return b;
    }

    /**
     * Save a rhythm made in code as a beat. The same rhythm with the same settings is reused,
     * so pressing again does not fill the library with copies.
     */
    public Beat addGenerated(String name, float[] samples, float bpm) throws Exception {
        File[] made = dir.listFiles((d, n) -> n.startsWith("gen_") && n.endsWith(".json"));
        if (made != null) for (File f : made) {
            Beat b = readMeta(f);
            if (b != null && name.equals(b.name) && sources.length(b.id) > 0) {
                b.length = sources.length(b.id);
                return b;
            }
        }
        Beat b = new Beat();
        b.id = "gen_" + Ids.next();
        b.name = name;
        b.added = System.currentTimeMillis();
        b.bpm = bpm;
        try (SourceWriter w = sources.newWriter(b.id)) { w.write(samples, 0, samples.length); }
        b.length = sources.length(b.id);
        save(b);
        return b;
    }

    /** Drop download leftovers like "[7E2cnlUEvHc]" or "_7E2cnlUEvHc" and underscores. */
    static String cleanName(String n) {
        if (n == null) return "إيقاع";
        String s = n.replaceAll("\\s*\\[[A-Za-z0-9_-]{6,}\\]\\s*", " ")
                .replaceAll("_[A-Za-z0-9-]{11}$", "")
                .replace('_', ' ')
                .replaceAll("\\s+", " ")
                .trim();
        return s.isEmpty() ? "إيقاع" : s;
    }

    public void rename(Beat b, String name) throws Exception {
        b.name = name;
        save(b);
    }

    private void save(Beat b) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", b.id);
        o.put("name", b.name);
        o.put("added", b.added);
        o.put("bpm", b.bpm);
        ProjectStore.writeText(new File(dir, b.id + ".json"), o.toString());
    }

    public void delete(Beat b) {
        if (b.builtin) return;
        for (String ext : new String[]{".json", ".f32", ".pk"}) //noinspection ResultOfMethodCallIgnored
            new File(dir, b.id + ext).delete();
    }

    /** New project: the beat (looping) on its own track and an empty track for you. */
    public Project newProject(ProjectStore store, Beat b) throws IOException {
        Project p = Project.create(b.name);
        p.beatMode = true;
        Track beat = p.tracks.get(0);
        beat.name = "الإيقاع";
        beat.loop = true;
        beat.bpm = b.bpm;
        beat.beatSrc = b.id;
        p.addTrack("صوتك");
        Clip c = new Clip();
        c.id = Ids.next();
        c.src = b.id;            // read from the shared beat library, no copy
        c.length = b.length;
        c.fadeIn = 0;
        c.fadeOut = 0;
        beat.clips.add(c);
        store.save(p);
        return p;
    }

    /** Delete a user beat; projects that use it get their own copy first so they keep working. */
    public void deleteKeepingProjects(ProjectStore store, Beat b) throws IOException {
        if (b.builtin) return;
        for (Project p : store.list()) {
            if (!p.usedSources().contains(b.id)) continue;
            File d = store.sourcesDir(p.id);
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
            File f = new File(d, b.id + ".f32");
            if (!f.exists()) java.nio.file.Files.copy(sources.file(b.id).toPath(), f.toPath());
            File pk = sources.peakFile(b.id);
            File pk2 = new File(d, b.id + ".pk");
            if (pk.exists() && !pk2.exists()) java.nio.file.Files.copy(pk.toPath(), pk2.toPath());
        }
        delete(b);
    }

    /** True when a project still needs this beat file (so it should not be deleted). */
    public static boolean usedBy(ProjectStore store, String beatId) {
        for (Project p : store.list()) if (p.usedSources().contains(beatId)) return true;
        return false;
    }
}
