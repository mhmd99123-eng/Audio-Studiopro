package com.mohammed.audiostudio.audio;

import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Projects live in files/projects/&lt;id&gt;/project.json with their audio in sources/. */
public final class ProjectStore {
    private final File root;

    public ProjectStore(File filesDir) {
        root = new File(filesDir, "projects");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
    }

    public File dir(String id) { return new File(root, id); }

    public File sourcesDir(String id) { return new File(dir(id), "sources"); }

    /** The picture of a project made from a video (video only, no sound). */
    public File videoFile(String id) { return new File(dir(id), "video.mp4"); }

    public List<Project> list() {
        List<Project> out = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs != null) for (File d : dirs) {
            try {
                Project p = load(d.getName());
                if (p != null) out.add(p);
            } catch (IOException | JSONException ignored) { }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.modified, a.modified));
        return out;
    }

    public Project load(String id) throws IOException, JSONException {
        File f = new File(dir(id), "project.json");
        if (!f.exists()) return null;
        return Project.fromJson(new JSONObject(readText(f)));
    }

    public synchronized void save(Project p) throws IOException {
        p.modified = System.currentTimeMillis();
        File d = dir(p.id);
        if (!d.exists() && !d.mkdirs()) throw new IOException("cannot create " + d);
        File tmp = new File(d, "project.json.tmp");
        File f = new File(d, "project.json");
        try {
            writeText(tmp, p.toJson().toString(1));
        } catch (JSONException e) {
            throw new IOException(e);
        }
        if (!tmp.renameTo(f)) {
            writeText(f, readText(tmp));
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    public void delete(String id) { deleteRecursive(dir(id)); }

    /** Copy a project with all its audio. Returns the new project. */
    public Project duplicate(String id, String newName) throws IOException, JSONException {
        Project src = load(id);
        if (src == null) throw new IOException("not found");
        String nid = Ids.next();
        File from = sourcesDir(id), to = sourcesDir(nid);
        //noinspection ResultOfMethodCallIgnored
        to.mkdirs();
        File[] files = from.listFiles();
        if (files != null) for (File f : files) copy(f, new File(to, f.getName()));
        if (videoFile(id).exists()) copy(videoFile(id), videoFile(nid));
        JSONObject o = src.toJson();
        o.put("id", nid);
        o.put("name", newName);
        o.put("created", System.currentTimeMillis());
        Project p = Project.fromJson(o);
        save(p);
        return p;
    }

    private static void copy(File a, File b) throws IOException {
        try (InputStream in = new FileInputStream(a); OutputStream out = new FileOutputStream(b)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static void deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    static String readText(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        }
    }

    static void writeText(File f, String s) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }
}
