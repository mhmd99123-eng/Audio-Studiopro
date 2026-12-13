package com.mohammed.audiostudio.audio;

import android.content.Context;
import android.net.Uri;

import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Edits;
import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The beat library: beats decoded once and reused in many projects. */
public final class BeatStore {
    public static final class Beat {
        public String id, name;
        public long length, added;
    }

    private final File dir;
    private final Sources sources;

    public BeatStore(Context c) {
        dir = new File(c.getFilesDir(), "beats");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        sources = new Sources(dir);
    }

    public Sources sources() { return sources; }

    public List<Beat> list() {
        List<Beat> out = new ArrayList<>();
        File[] files = dir.listFiles((d, n) -> n.endsWith(".json"));
        if (files != null) for (File f : files) {
            try {
                JSONObject o = new JSONObject(ProjectStore.readText(f));
                Beat b = new Beat();
                b.id = o.getString("id");
                b.name = o.optString("name", "إيقاع");
                b.added = o.optLong("added");
                b.length = sources.length(b.id);
                if (b.length > 0) out.add(b);
            } catch (Exception ignored) { }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.added, a.added));
        return out;
    }

    public Beat add(Context ctx, Uri uri, Progress progress) throws Exception {
        String id = Importer.importUri(ctx, uri, sources, progress);
        Beat b = new Beat();
        b.id = id;
        b.name = Importer.displayName(ctx, uri);
        b.added = System.currentTimeMillis();
        b.length = sources.length(id);
        save(b);
        return b;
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
        ProjectStore.writeText(new File(dir, b.id + ".json"), o.toString());
    }

    public void delete(Beat b) {
        for (String ext : new String[]{".json", ".f32", ".pk"}) //noinspection ResultOfMethodCallIgnored
            new File(dir, b.id + ext).delete();
    }

    /** New project with the beat on its own track and an empty track for the voice. */
    public Project newProject(ProjectStore store, Beat b) throws IOException {
        Project p = Project.create(b.name);
        p.beatMode = true;
        Track beat = p.tracks.get(0);
        beat.name = "الإيقاع";
        Track voice = p.addTrack("صوتك");
        String src = Ids.next();
        File sd = store.sourcesDir(p.id);
        //noinspection ResultOfMethodCallIgnored
        sd.mkdirs();
        copy(sources.file(b.id), new File(sd, src + ".f32"));
        File pk = sources.peakFile(b.id);
        if (pk.exists()) copy(pk, new File(sd, src + ".pk"));
        Clip c = new Clip();
        c.id = Ids.next();
        c.src = src;
        c.length = b.length;
        c.fadeIn = Edits.EDGE_FADE;
        c.fadeOut = Edits.EDGE_FADE;
        beat.clips.add(c);
        store.save(p);
        return p;
    }

    private static void copy(File a, File b) throws IOException {
        try (InputStream in = new FileInputStream(a); OutputStream out = new FileOutputStream(b)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
}
