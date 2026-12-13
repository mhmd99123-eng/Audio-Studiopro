package com.mohammed.audiostudio.audio;

import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.Arrays;

/** Appends float samples to a raw source file and builds its waveform peaks on the way. */
public final class SourceWriter implements Closeable {
    public static final int PEAK_BLOCK = 256;

    private final File file, peakFile;
    private final FileOutputStream out;
    private final FileChannel ch;
    private ByteBuffer bb = ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN);
    private volatile long length;
    private float[] peaks = new float[1024];
    private volatile int nPeaks;
    private float blockMax;
    private int blockCount;
    private boolean closed;

    public SourceWriter(File file, File peakFile) throws IOException {
        this.file = file;
        this.peakFile = peakFile;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
        out = new FileOutputStream(file);
        ch = out.getChannel();
    }

    public void write(float[] buf, int off, int n) throws IOException {
        int needed = n * 4;
        if (bb.capacity() < needed) bb = ByteBuffer.allocate(needed).order(ByteOrder.LITTLE_ENDIAN);
        bb.clear();
        for (int i = off; i < off + n; i++) {
            float v = buf[i];
            if (Float.isNaN(v) || Float.isInfinite(v)) v = 0f;
            bb.putFloat(v);
            float a = Math.abs(v);
            if (a > blockMax) blockMax = a;
            if (++blockCount == PEAK_BLOCK) pushPeak();
        }
        bb.flip();
        while (bb.hasRemaining()) ch.write(bb);
        length += n;
    }

    private synchronized void pushPeak() {
        if (nPeaks == peaks.length) peaks = Arrays.copyOf(peaks, peaks.length * 2);
        peaks[nPeaks++] = blockMax;
        blockMax = 0f;
        blockCount = 0;
    }

    public long length() { return length; }

    /** Peaks written so far (one per PEAK_BLOCK samples). */
    public synchronized float[] peaksSnapshot() { return Arrays.copyOf(peaks, nPeaks); }

    public String id() {
        String n = file.getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        if (blockCount > 0) pushPeak();
        ch.force(false);
        out.close();
        if (peakFile != null) Sources.writePeaks(peakFile, peaksSnapshot());
    }
}
