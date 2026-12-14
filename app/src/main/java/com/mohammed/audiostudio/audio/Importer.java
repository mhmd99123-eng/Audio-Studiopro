package com.mohammed.audiostudio.audio;

import android.content.Context;
import android.database.Cursor;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.dsp.Resampler;
import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;

/** Decodes any audio (or the audio of a video) to a mono 48 kHz project source. */
public final class Importer {
    private Importer() {}

    public static String displayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null) {
                    int dot = n.lastIndexOf('.');
                    return dot > 0 ? n.substring(0, dot) : n;
                }
            }
        } catch (RuntimeException ignored) { }
        return "ملف";
    }

    interface DataSource { void set(MediaExtractor ex) throws IOException; }

    /** Returns the new source id. */
    public static String importUri(Context ctx, Uri uri, Sources sources, Progress progress) throws IOException {
        return decode(ctx, ex -> ex.setDataSource(ctx, uri, null), sources, Ids.next(), progress);
    }

    /** Decode an audio file shipped inside the app (stored uncompressed in the APK). */
    public static String importAsset(Context ctx, String path, Sources sources, String id, Progress progress) throws IOException {
        try (android.content.res.AssetFileDescriptor afd = ctx.getAssets().openFd(path)) {
            return decode(ctx, ex -> ex.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength()),
                    sources, id, progress);
        }
    }

    private static String decode(Context ctx, DataSource source, Sources sources, String id, Progress progress) throws IOException {
        File tmp = new File(ctx.getCacheDir(), "import-" + Ids.next() + ".f32");
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        int rate;
        try {
            source.set(ex);
            int trackIndex = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { trackIndex = i; fmt = f; break; }
            }
            if (trackIndex < 0) throw new IOException("الملف ما فيه صوت");
            ex.selectTrack(trackIndex);
            long durUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
            rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int pcm = 2; // AudioFormat.ENCODING_PCM_16BIT
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();

            try (SourceWriter w = new SourceWriter(tmp, null)) {
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                boolean inDone = false, outDone = false;
                float[] mono = new float[0];
                while (!outDone) {
                    boolean busy = false;
                    // Feed all free input buffers and take all ready output without waiting
                    // while there is work (waiting 10 ms per packet made import slow).
                    while (!inDone) {
                        int ii = codec.dequeueInputBuffer(0);
                        if (ii < 0) break;
                        busy = true;
                        ByteBuffer ib = codec.getInputBuffer(ii);
                        int size = ib == null ? -1 : ex.readSampleData(ib, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            long t = ex.getSampleTime();
                            codec.queueInputBuffer(ii, 0, size, Math.max(0, t), 0);
                            ex.advance();
                            if (durUs > 0 && !progress.update(0.7f * Math.min(1f, (float) t / durUs)))
                                throw new Progress.Cancelled();
                        }
                    }
                    while (true) {
                        int oi = codec.dequeueOutputBuffer(info, busy ? 0 : 5_000);
                        if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) break;
                        busy = true;
                        if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            MediaFormat of = codec.getOutputFormat();
                            if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                            if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                            if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcm = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                        } else if (oi >= 0) {
                            ByteBuffer ob = codec.getOutputBuffer(oi);
                            if (ob != null && info.size > 0) {
                                ob.position(info.offset);
                                ob.limit(info.offset + info.size);
                                ByteBuffer le = ob.slice().order(ByteOrder.LITTLE_ENDIAN);
                                int bytesPer = pcm == 4 ? 4 : (pcm == 3 ? 1 : 2); // FLOAT=4, 8BIT=3, 16BIT=2
                                int frames = info.size / (bytesPer * Math.max(1, channels));
                                if (mono.length < frames) mono = new float[frames];
                                for (int f = 0; f < frames; f++) {
                                    float sm = 0f;
                                    for (int c = 0; c < channels; c++) {
                                        int off = (f * channels + c) * bytesPer;
                                        if (bytesPer == 4) sm += le.getFloat(off);
                                        else if (bytesPer == 2) sm += le.getShort(off) / 32768f;
                                        else sm += ((le.get(off) & 0xFF) - 128) / 128f;
                                    }
                                    mono[f] = sm / Math.max(1, channels);
                                }
                                w.write(mono, 0, frames);
                            }
                            codec.releaseOutputBuffer(oi, false);
                            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) { outDone = true; break; }
                        }
                    }
                }
            }
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (RuntimeException ignored) { }
                codec.release();
            }
            ex.release();
        }

        try {
            if (tmp.length() == 0) throw new IOException("ما قدرت أقرأ الصوت من الملف");
            try (RandomAccessFile raf = new RandomAccessFile(tmp, "r"); FileChannel ch = raf.getChannel();
                 SourceWriter out = sources.newWriter(id)) {
                MappedByteBuffer mb = ch.map(FileChannel.MapMode.READ_ONLY, 0, tmp.length());
                mb.order(ByteOrder.LITTLE_ENDIAN);
                final FloatBuffer fb = mb.asFloatBuffer();
                final int len = fb.capacity();
                if (rate == Project.SAMPLE_RATE) {
                    float[] buf = new float[8192];
                    for (int pos = 0; pos < len; pos += buf.length) {
                        int n = Math.min(buf.length, len - pos);
                        fb.position(pos);
                        fb.get(buf, 0, n);
                        out.write(buf, 0, n);
                        if (!progress.update(0.7f + 0.3f * pos / len)) throw new Progress.Cancelled();
                    }
                } else {
                    Resampler.resample(new Resampler.Input() {
                        public float get(int i) { return fb.get(i); }
                        public int length() { return len; }
                    }, rate, Project.SAMPLE_RATE, (b, n) -> out.write(b, 0, n), f -> progress.update(0.7f + 0.3f * f));
                }
            }
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            sources.file(id).delete();
            //noinspection ResultOfMethodCallIgnored
            sources.peakFile(id).delete();
            throw e;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
        return id;
    }
}
