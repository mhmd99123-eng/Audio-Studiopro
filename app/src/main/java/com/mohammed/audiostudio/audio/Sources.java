package com.mohammed.audiostudio.audio;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Raw audio sources of one project: mono 32-bit float little-endian files at the project rate,
 * read through memory maps, plus cached waveform peaks.
 */
public final class Sources {
    public interface PeaksListener { void onPeaksReady(String id); }

    private final File dir;
    private final Map<String, FloatBuffer> maps = new HashMap<>();
    private final Map<String, Long> mapLengths = new HashMap<>();
    private final Map<String, float[]> peaks = new HashMap<>();
    private final Map<String, SourceWriter> live = new HashMap<>();
    private final ExecutorService peakWorker = Executors.newSingleThreadExecutor();
    private final java.util.Set<String> pending = new java.util.HashSet<>();
    private volatile PeaksListener listener;

    /** Read-only folder of shared sources (the beat library), or null. */
    private final File shared;

    public Sources(File dir) { this(dir, null); }

    public Sources(File dir, File shared) {
        this.dir = dir;
        this.shared = shared;
        if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
    }

    public File dir() { return dir; }

    public void setListener(PeaksListener l) { listener = l; }

    public File file(String id) {
        File f = new File(dir, id + ".f32");
        if (!f.exists() && shared != null) {
            File g = new File(shared, id + ".f32");
            if (g.exists()) return g;
        }
        return f;
    }

    public File peakFile(String id) {
        File f = new File(dir, id + ".pk");
        if (!f.exists() && shared != null && !new File(dir, id + ".f32").exists()) {
            File g = new File(shared, id + ".pk");
            if (g.exists() || new File(shared, id + ".f32").exists()) return g;
        }
        return f;
    }

    public SourceWriter newWriter(String id) throws IOException {
        return new SourceWriter(new File(dir, id + ".f32"), new File(dir, id + ".pk"));
    }

    /** Register a writer that is still recording, so the waveform can be drawn live. */
    public synchronized void setLive(String id, SourceWriter w) {
        if (w == null) live.remove(id); else live.put(id, w);
        maps.remove(id);
        peaks.remove(id);
    }

    public long length(String id) {
        SourceWriter w;
        synchronized (this) { w = live.get(id); }
        if (w != null) return w.length();
        return file(id).length() / 4;
    }

    private synchronized FloatBuffer view(String id) throws IOException {
        long len = file(id).length() / 4;
        FloatBuffer fb = maps.get(id);
        Long known = mapLengths.get(id);
        if (fb == null || known == null || known != len) {
            if (len == 0) return null;
            try (RandomAccessFile raf = new RandomAccessFile(file(id), "r"); FileChannel ch = raf.getChannel()) {
                MappedByteBuffer mb = ch.map(FileChannel.MapMode.READ_ONLY, 0, len * 4);
                mb.order(ByteOrder.LITTLE_ENDIAN);
                fb = mb.asFloatBuffer();
            }
            maps.put(id, fb);
            mapLengths.put(id, len);
        }
        return fb.duplicate();
    }

    /** Read n samples from pos into dst. Outside the file is silence. Returns n. */
    public int read(String id, long pos, float[] dst, int off, int n) {
        int filled = 0;
        try {
            FloatBuffer fb = view(id);
            if (fb != null) {
                long len = fb.capacity();
                long from = Math.max(0, pos), to = Math.min(len, pos + n);
                if (to > from) {
                    int lead = (int) (from - pos);
                    for (int i = 0; i < lead; i++) dst[off + i] = 0f;
                    fb.position((int) from);
                    fb.get(dst, off + lead, (int) (to - from));
                    filled = (int) (to - pos);
                }
            }
        } catch (IOException | RuntimeException e) {
            filled = 0;
        }
        for (int i = Math.max(0, filled); i < n; i++) dst[off + i] = 0f;
        return n;
    }

    /** Waveform peaks (max |x| per SourceWriter.PEAK_BLOCK samples), or null while loading. */
    public float[] peaks(String id) {
        SourceWriter w;
        synchronized (this) {
            w = live.get(id);
            if (w == null) {
                float[] p = peaks.get(id);
                if (p != null) return p;
            }
        }
        if (w != null) return w.peaksSnapshot();
        requestPeaks(id);
        return null;
    }

    private void requestPeaks(String id) {
        synchronized (this) {
            if (!pending.add(id)) return;
        }
        peakWorker.execute(() -> {
            float[] p = null;
            File pk = peakFile(id);
            long expected = (length(id) + SourceWriter.PEAK_BLOCK - 1) / SourceWriter.PEAK_BLOCK;
            if (pk.exists()) {
                p = readPeaks(pk);
                if (p != null && p.length != expected) p = null;
            }
            if (p == null) {
                p = computePeaks(id);
                try { writePeaks(pk, p); } catch (IOException ignored) { }
            }
            synchronized (Sources.this) {
                peaks.put(id, p);
                pending.remove(id);
            }
            PeaksListener l = listener;
            if (l != null) l.onPeaksReady(id);
        });
    }

    private float[] computePeaks(String id) {
        long len = length(id);
        int blocks = (int) ((len + SourceWriter.PEAK_BLOCK - 1) / SourceWriter.PEAK_BLOCK);
        float[] p = new float[blocks];
        float[] buf = new float[SourceWriter.PEAK_BLOCK * 64];
        for (long pos = 0; pos < len; pos += buf.length) {
            int n = (int) Math.min(buf.length, len - pos);
            read(id, pos, buf, 0, n);
            for (int i = 0; i < n; i++) {
                int b = (int) ((pos + i) / SourceWriter.PEAK_BLOCK);
                float a = Math.abs(buf[i]);
                if (a > p[b]) p[b] = a;
            }
        }
        return p;
    }

    static void writePeaks(File f, float[] p) throws IOException {
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f)))) {
            o.writeInt(p.length);
            for (float v : p) o.writeFloat(v);
        }
    }

    static float[] readPeaks(File f) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int n = in.readInt();
            if (n < 0 || n > 50_000_000) return null;
            float[] p = new float[n];
            for (int i = 0; i < n; i++) p[i] = in.readFloat();
            return p;
        } catch (IOException e) {
            return null;
        }
    }

    /** Delete source files that are not in keep. */
    public synchronized void deleteUnused(java.util.Set<String> keep) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            int dot = n.lastIndexOf('.');
            String id = dot > 0 ? n.substring(0, dot) : n;
            if (!keep.contains(id) && !live.containsKey(id)) {
                maps.remove(id);
                peaks.remove(id);
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    public void shutdown() { peakWorker.shutdownNow(); }
}
