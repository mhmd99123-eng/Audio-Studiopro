package com.mohammed.audiostudio.audio;

import android.content.Context;
import android.net.Uri;

import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.dsp.SfxSynth;
import com.mohammed.audiostudio.model.Project;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The sound effects the user can drop on the timeline: the ones made by {@link SfxSynth} and the
 * user's own files, kept in files/sfx so they are there in every project. A project always gets
 * its own copy, so removing an effect from the library never breaks a project.
 */
public final class SfxStore {
    public static final class Item {
        public String id, name;
        public long length, added;
        public float gainDb;
        /** Null for the user's own effects. */
        public SfxSynth.Sfx builtin;
    }

    private final File dir;
    private final Sources sources;

    public SfxStore(Context c) {
        dir = new File(c.getFilesDir(), "sfx");
        sources = new Sources(dir);
    }

    public void shutdown() { sources.shutdown(); }

    public static List<Item> builtins(int group) {
        List<Item> out = new ArrayList<>();
        for (SfxSynth.Sfx s : SfxSynth.ALL) {
            if (s.group != group) continue;
            Item i = new Item();
            i.id = s.id;
            i.name = s.name;
            i.builtin = s;
            i.gainDb = s.gainDb;
            i.length = Math.round(s.seconds * Project.SAMPLE_RATE);
            out.add(i);
        }
        return out;
    }

    /** The user's own effects, newest first. */
    public List<Item> mine() {
        List<Item> out = new ArrayList<>();
        File[] files = dir.listFiles((d, n) -> n.endsWith(".json"));
        if (files != null) for (File f : files) {
            try {
                JSONObject o = new JSONObject(ProjectStore.readText(f));
                Item i = new Item();
                i.id = o.getString("id");
                i.name = o.optString("name", "مؤثر");
                i.added = o.optLong("added");
                i.gainDb = -6f;
                i.length = sources.length(i.id);
                if (i.length > 0) out.add(i);
            } catch (Exception ignored) { }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.added, a.added));
        return out;
    }

    public Item add(Context ctx, Uri uri, Progress progress) throws Exception {
        Item i = new Item();
        i.id = Importer.importUri(ctx, uri, sources, progress);
        i.name = Importer.displayName(ctx, uri).replace('_', ' ').trim();
        i.added = System.currentTimeMillis();
        i.length = sources.length(i.id);
        save(i);
        return i;
    }

    public void rename(Item i, String name) throws Exception { i.name = name; save(i); }

    private void save(Item i) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", i.id);
        o.put("name", i.name);
        o.put("added", i.added);
        ProjectStore.writeText(new File(dir, i.id + ".json"), o.toString());
    }

    public void delete(Item i) {
        if (i.builtin != null) return;
        for (String ext : new String[]{".json", ".f32", ".pk"}) //noinspection ResultOfMethodCallIgnored
            new File(dir, i.id + ext).delete();
    }

    /** The sound itself, for listening (at most 15 seconds). */
    public float[] audio(Item i) {
        if (i.builtin != null) return SfxSynth.render(i.builtin.id, Project.SAMPLE_RATE);
        float[] x = new float[(int) Math.min(i.length, 15L * Project.SAMPLE_RATE)];
        sources.read(i.id, 0, x, 0, x.length);
        return x;
    }

    /** Put the effect in a project's own sources and return the source id. Used again when already there. */
    public String copyInto(Item i, Sources project) throws IOException {
        String id = (i.builtin != null ? "sfx1-" : "mysfx-") + i.id;
        File to = project.file(id);
        if (to.length() == i.length * 4) return id;
        if (i.builtin != null) {
            float[] x = SfxSynth.render(i.builtin.id, Project.SAMPLE_RATE);
            try (SourceWriter w = project.newWriter(id)) { w.write(x, 0, x.length); }
        } else {
            Files.copy(sources.file(i.id).toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return id;
    }
}
