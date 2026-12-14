package com.mohammed.audiostudio.audio;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import com.mohammed.audiostudio.dsp.BlockFx;
import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.dsp.Loudness;
import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.List;

/** Mixdown and export to Music/AudioStudio. */
public final class Exporter {
    public enum Format { M4A, WAV }

    public static final class Result {
        public final Uri uri;
        public final String name;
        public final float loudnessBefore, loudnessAfter;

        Result(Uri uri, String name, float before, float after) {
            this.uri = uri; this.name = name; this.loudnessBefore = before; this.loudnessAfter = after;
        }
    }

    private static final int SR = Project.SAMPLE_RATE;
    private static final int CHUNK = 8192;

    private Exporter() {}

    /**
     * @param targetLufs loudness target, or NaN to keep the mix level (peaks still limited to -1 dB)
     */
    public static Result export(Context ctx, List<Track> tracks, Sources sources, long from, long to,
                                String baseName, Format format, float targetLufs, Progress progress) throws IOException {
        return render(ctx, tracks, sources, from, to, baseName, targetLufs, progress, (source, name, p) ->
                format == Format.WAV ? new Out(writeWav(ctx, source, name, p), name + ".wav")
                        : new Out(writeM4a(ctx, source, name, p), name + ".m4a"));
    }

    /**
     * Export a video project: the original picture (copied untouched) with the new sound,
     * saved to Movies/AudioStudio so it shows in the gallery. The sound runs exactly as long as
     * the picture: what is past the end is left out, a shorter sound ends in silence.
     */
    public static Result exportVideo(Context ctx, List<Track> tracks, Sources sources, File picture, long videoLength,
                                     String baseName, float targetLufs, Progress progress) throws IOException {
        if (!picture.exists()) throw new IOException("ملف الفيديو الأصلي مو موجود في المشروع");
        return render(ctx, tracks, sources, 0, videoLength, baseName, targetLufs, progress, (source, name, p) ->
                new Out(writeVideo(ctx, source, picture, name, p), name + ".mp4"));
    }

    private static final class Out {
        final Uri uri; final String name;
        Out(Uri uri, String name) { this.uri = uri; this.name = name; }
    }

    private interface Writer { Out write(File source, String name, Progress p) throws IOException; }

    private static Result render(Context ctx, List<Track> tracks, Sources sources, long from, long to,
                                 String baseName, float targetLufs, Progress progress, Writer writer) throws IOException {
        if (to <= from) throw new IOException("ما فيه صوت للتصدير");
        // The metronome is for you, not for the listeners.
        List<Track> kept = new java.util.ArrayList<>();
        for (Track t : tracks) if (!t.click) kept.add(t);
        tracks = kept;
        long total = to - from;
        File mix = new File(ctx.getCacheDir(), "mix-" + Ids.next() + ".f32");
        File limited = new File(ctx.getCacheDir(), "lim-" + Ids.next() + ".f32");
        try {
            // Pass 1: render the mix and measure it.
            Loudness.Meter meter = new Loudness.Meter(SR);
            Mixer mixer = new Mixer(sources);
            float[] buf = new float[CHUNK];
            try (SourceWriter w = new SourceWriter(mix, null)) {
                for (long pos = from; pos < to; pos += CHUNK) {
                    int n = (int) Math.min(CHUNK, to - pos);
                    mixer.renderMix(tracks, pos, buf, n, null);
                    meter.add(buf, 0, n);
                    w.write(buf, 0, n);
                    if (!progress.update(0.35f * (pos - from) / total)) throw new Progress.Cancelled();
                }
            }
            float before = meter.integrated();
            float gainDb = 0f;
            boolean loud = !Float.isNaN(targetLufs) && before > -69f;
            if (loud) gainDb = Math.max(-30f, Math.min(30f, targetLufs - before));

            // Pass 2: gain + limiter, measured again.
            float after = limitPass(mix, limited, gainDb, f -> progress.update(0.35f + 0.25f * f));
            File source = limited;
            if (loud && Math.abs(targetLufs - after) > 0.4f) {
                // Limiting took some loudness away: one corrective pass.
                after = limitPass(limited, mix, targetLufs - after, f -> progress.update(0.6f + 0.1f * f));
                source = mix;
            }

            String name = baseName.replaceAll("[\\\\/:*?\"<>|]", " ").trim();
            if (name.isEmpty()) name = "تسجيل";
            name = name + " " + new java.text.SimpleDateFormat("yyyy-MM-dd HH.mm", java.util.Locale.US).format(new java.util.Date());
            Out o = writer.write(source, name, f -> progress.update(0.7f + 0.3f * f));
            progress.update(1f);
            return new Result(o.uri, o.name, before, after);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            mix.delete();
            //noinspection ResultOfMethodCallIgnored
            limited.delete();
        }
    }

    private static float limitPass(File in, File out, float gainDb, Progress progress) throws IOException {
        Loudness.Limiter lim = new Loudness.Limiter(SR, -1.0f);
        lim.setInputGain(Dsp.dbToGain(gainDb));
        Loudness.Meter meter = new Loudness.Meter(SR);
        try (Reader r = new Reader(in); SourceWriter w = new SourceWriter(out, null)) {
            runAligned(lim, r, w, meter, progress);
        }
        return meter.integrated();
    }

    /** Feed a streaming effect and write its time-aligned output. */
    static void runAligned(BlockFx fx, Reader r, SourceWriter w, Loudness.Meter meter, Progress progress) throws IOException {
        long len = r.length;
        int lat = fx.latency();
        float[] in = new float[CHUNK], out = new float[CHUNK];
        long fed = 0, total = len + lat;
        while (fed < total) {
            int n = (int) Math.min(CHUNK, total - fed);
            r.read(fed, in, n);
            fx.process(in, 0, out, 0, n);
            int skip = (int) Math.max(0, Math.min(n, lat - fed));
            int count = n - skip;
            long outPos = fed + skip - lat;
            count = (int) Math.max(0, Math.min(count, len - outPos));
            if (count > 0) {
                if (meter != null) meter.add(out, skip, count);
                w.write(out, skip, count);
            }
            fed += n;
            if (!progress.update((float) fed / total)) throw new Progress.Cancelled();
        }
    }

    /** Sequential/random reader for a raw float file. */
    static final class Reader implements AutoCloseable {
        final long length;
        private final RandomAccessFile raf;
        private final FloatBuffer fb;

        Reader(File f) throws IOException {
            raf = new RandomAccessFile(f, "r");
            length = f.length() / 4;
            if (length > 0) {
                MappedByteBuffer mb = raf.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, length * 4);
                mb.order(ByteOrder.LITTLE_ENDIAN);
                fb = mb.asFloatBuffer();
            } else fb = null;
        }

        void read(long pos, float[] dst, int n) {
            int i = 0;
            if (fb != null && pos < length) {
                int avail = (int) Math.min(n, length - pos);
                fb.position((int) pos);
                fb.get(dst, 0, avail);
                i = avail;
            }
            for (; i < n; i++) dst[i] = 0f;
        }

        @Override
        public void close() throws IOException { raf.close(); }
    }

    private static Uri insert(Context ctx, String displayName, String mime) throws IOException {
        boolean video = mime.startsWith("video/");
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, (video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC) + "/AudioStudio");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri collection = video ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri uri = ctx.getContentResolver().insert(collection, v);
        if (uri == null) throw new IOException(video ? "تعذّر إنشاء الفيديو في الاستديو" : "تعذّر إنشاء الملف في مجلد الموسيقى");
        return uri;
    }

    private static void publish(Context ctx, Uri uri) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        ctx.getContentResolver().update(uri, v, null, null);
    }

    private static Uri writeWav(Context ctx, File src, String name, Progress progress) throws IOException {
        Uri uri = insert(ctx, name + ".wav", "audio/x-wav");
        ContentResolver cr = ctx.getContentResolver();
        boolean ok = false;
        try (Reader r = new Reader(src); OutputStream os0 = cr.openOutputStream(uri, "w")) {
            if (os0 == null) throw new IOException("تعذّر فتح الملف");
            OutputStream os = new BufferedOutputStream(os0, 1 << 16);
            long n = r.length;
            long dataBytes = n * 2;
            ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            h.putInt(0x46464952).putInt((int) (36 + dataBytes)).putInt(0x45564157)
                    .putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 1)
                    .putInt(SR).putInt(SR * 2).putShort((short) 2).putShort((short) 16)
                    .putInt(0x61746164).putInt((int) dataBytes);
            os.write(h.array());
            float[] buf = new float[CHUNK];
            byte[] bytes = new byte[CHUNK * 2];
            for (long pos = 0; pos < n; pos += CHUNK) {
                int c = (int) Math.min(CHUNK, n - pos);
                r.read(pos, buf, c);
                for (int i = 0; i < c; i++) {
                    int s = Math.round(Math.max(-1f, Math.min(1f, buf[i])) * 32767f);
                    bytes[2 * i] = (byte) s;
                    bytes[2 * i + 1] = (byte) (s >> 8);
                }
                os.write(bytes, 0, c * 2);
                if (!progress.update((float) pos / n)) throw new Progress.Cancelled();
            }
            os.flush();
            ok = true;
        } finally {
            if (ok) publish(ctx, uri); else cr.delete(uri, null, null);
        }
        return uri;
    }

    private static Uri writeM4a(Context ctx, File src, String name, Progress progress) throws IOException {
        Uri uri = insert(ctx, name + ".m4a", "audio/mp4");
        ContentResolver cr = ctx.getContentResolver();
        boolean ok = false;
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "rw")) {
            if (pfd == null) throw new IOException("تعذّر فتح الملف");
            ok = encodeAac(src, new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4), progress);
        } finally {
            if (ok) publish(ctx, uri); else cr.delete(uri, null, null);
        }
        if (!ok) throw new IOException("تعذّر ترميز الملف");
        return uri;
    }

    private static Uri writeVideo(Context ctx, File src, File picture, String name, Progress progress) throws IOException {
        File aac = new File(ctx.getCacheDir(), "snd-" + Ids.next() + ".m4a");
        try {
            if (!encodeAac(src, new MediaMuxer(aac.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4),
                    f -> progress.update(0.7f * f))) throw new IOException("تعذّر ترميز الصوت");
            Uri uri = insert(ctx, name + ".mp4", "video/mp4");
            ContentResolver cr = ctx.getContentResolver();
            boolean ok = false;
            try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "rw")) {
                if (pfd == null) throw new IOException("تعذّر فتح الملف");
                VideoIO.join(picture, aac, pfd.getFileDescriptor(), f -> progress.update(0.7f + 0.3f * f));
                ok = true;
            } finally {
                if (ok) publish(ctx, uri); else cr.delete(uri, null, null);
            }
            return uri;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            aac.delete();
        }
    }

    /** Encode a raw mono float file as stereo AAC 192k into muxer (which this releases). */
    private static boolean encodeAac(File src, MediaMuxer muxer, Progress progress) throws IOException {
        boolean ok = false;
        MediaCodec enc = null;
        try (Reader r = new Reader(src)) {
            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SR, 2);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, 192_000);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 << 16);
            enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            int muxTrack = -1;
            boolean muxStarted = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long n = r.length, fed = 0;
            boolean inDone = false, outDone = false;
            float[] buf = new float[4096];
            while (!outDone) {
                boolean busy = false;
                // Fill every free input buffer, then take every finished packet, without waiting
                // while there is work to do (waiting for one packet at a time made export slow).
                while (!inDone) {
                    int ii = enc.dequeueInputBuffer(0);
                    if (ii < 0) break;
                    busy = true;
                    ByteBuffer ib = enc.getInputBuffer(ii);
                    if (ib == null) throw new IOException("encoder input");
                    ib.clear();
                    ib.order(ByteOrder.LITTLE_ENDIAN);
                    int frames = (int) Math.min(Math.min(buf.length, ib.remaining() / 4), n - fed);
                    long pts = fed * 1_000_000L / SR;
                    if (frames <= 0) {
                        enc.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inDone = true;
                    } else {
                        r.read(fed, buf, frames);
                        for (int i = 0; i < frames; i++) {
                            short sv = (short) Math.round(Math.max(-1f, Math.min(1f, buf[i])) * 32767f);
                            ib.putShort(sv);
                            ib.putShort(sv);
                        }
                        enc.queueInputBuffer(ii, 0, frames * 4, pts, 0);
                        fed += frames;
                        if (!progress.update(0.95f * fed / n)) throw new Progress.Cancelled();
                    }
                }
                while (true) {
                    int oi = enc.dequeueOutputBuffer(info, busy ? 0 : 5_000);
                    if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) break;
                    busy = true;
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        muxTrack = muxer.addTrack(enc.getOutputFormat());
                        muxer.start();
                        muxStarted = true;
                    } else if (oi >= 0) {
                        ByteBuffer ob = enc.getOutputBuffer(oi);
                        boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        if (ob != null && info.size > 0 && !config && muxStarted) {
                            ob.position(info.offset);
                            ob.limit(info.offset + info.size);
                            muxer.writeSampleData(muxTrack, ob, info);
                        }
                        enc.releaseOutputBuffer(oi, false);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) { outDone = true; break; }
                    }
                }
            }
            if (muxStarted) muxer.stop();
            ok = muxStarted;
        } finally {
            if (enc != null) {
                try { enc.stop(); } catch (RuntimeException ignored) { }
                enc.release();
            }
            try { muxer.release(); } catch (RuntimeException ignored) { }
        }
        return ok;
    }
}
