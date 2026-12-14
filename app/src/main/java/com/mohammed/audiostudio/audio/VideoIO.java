package com.mohammed.audiostudio.audio;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;

import com.mohammed.audiostudio.dsp.Progress;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * The picture side of video projects. The picture is never decoded or re-encoded: on import its
 * compressed frames are copied as they are into the project, and on export they are copied again
 * next to the new sound. So the quality stays exactly the same and both steps are fast.
 */
public final class VideoIO {
    private VideoIO() {}

    public static boolean hasVideo(Context ctx, Uri uri) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(ctx, uri, null);
            return find(ex, "video/") >= 0;
        } catch (IOException | RuntimeException e) {
            return false;
        } finally {
            ex.release();
        }
    }

    /**
     * Copy the picture track of a video into out (MP4, no sound).
     * @return the picture length in microseconds
     */
    public static long copyPicture(Context ctx, Uri uri, File out, Progress progress) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mux = null;
        boolean ok = false;
        try {
            ex.setDataSource(ctx, uri, null);
            int vi = find(ex, "video/");
            if (vi < 0) throw new IOException("الملف ما فيه صورة فيديو");
            MediaFormat f = ex.getTrackFormat(vi);
            long dur = f.containsKey(MediaFormat.KEY_DURATION) ? f.getLong(MediaFormat.KEY_DURATION) : 0;
            ex.selectTrack(vi);
            mux = new MediaMuxer(out.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (f.containsKey(MediaFormat.KEY_ROTATION)) mux.setOrientationHint(f.getInteger(MediaFormat.KEY_ROTATION));
            int t;
            try {
                t = mux.addTrack(f);
            } catch (RuntimeException e) {
                throw new IOException("صيغة الفيديو هذي ما أقدر أرجعها بعد التعديل");
            }
            mux.start();
            ByteBuffer buf = ByteBuffer.allocateDirect(bufferSize(f));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long last = 0;
            while (true) {
                buf.clear();
                int size = ex.readSampleData(buf, 0);
                if (size < 0) break;
                long time = ex.getSampleTime();
                last = Math.max(last, time);
                info.set(0, size, time, flags(ex));
                mux.writeSampleData(t, buf, info);
                ex.advance();
                if (dur > 0 && !progress.update(Math.min(1f, (float) time / dur))) throw new Progress.Cancelled();
            }
            mux.stop();
            ok = true;
            return dur > 0 ? dur : last;
        } finally {
            ex.release();
            if (mux != null) try { mux.release(); } catch (RuntimeException ignored) { }
            //noinspection ResultOfMethodCallIgnored
            if (!ok) out.delete();
        }
    }

    /** Put the picture of videoOnly and the sound of audioM4a into one MP4 written to out. */
    static void join(File videoOnly, File audioM4a, FileDescriptor out, Progress progress) throws IOException {
        MediaExtractor v = new MediaExtractor(), a = new MediaExtractor();
        MediaMuxer mux = null;
        try {
            v.setDataSource(videoOnly.getPath());
            a.setDataSource(audioM4a.getPath());
            int vi = find(v, "video/"), ai = find(a, "audio/");
            if (vi < 0 || ai < 0) throw new IOException("ملف الفيديو الأصلي ناقص");
            v.selectTrack(vi);
            a.selectTrack(ai);
            MediaFormat vf = v.getTrackFormat(vi), af = a.getTrackFormat(ai);
            long dur = vf.containsKey(MediaFormat.KEY_DURATION) ? vf.getLong(MediaFormat.KEY_DURATION) : 0;
            mux = new MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (vf.containsKey(MediaFormat.KEY_ROTATION)) mux.setOrientationHint(vf.getInteger(MediaFormat.KEY_ROTATION));
            int vt = mux.addTrack(vf), at = mux.addTrack(af);
            mux.start();
            ByteBuffer buf = ByteBuffer.allocateDirect(Math.max(bufferSize(vf), bufferSize(af)));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean vDone = false, aDone = false;
            while (!vDone || !aDone) {
                // Write in time order so players never wait for one of the two.
                boolean useV = !vDone && (aDone || v.getSampleTime() <= a.getSampleTime());
                MediaExtractor e = useV ? v : a;
                buf.clear();
                int size = e.readSampleData(buf, 0);
                if (size < 0) {
                    if (useV) vDone = true; else aDone = true;
                    continue;
                }
                long time = e.getSampleTime();
                info.set(0, size, time, flags(e));
                mux.writeSampleData(useV ? vt : at, buf, info);
                e.advance();
                if (useV && dur > 0 && !progress.update(Math.min(1f, (float) time / dur))) throw new Progress.Cancelled();
            }
            mux.stop();
        } finally {
            v.release();
            a.release();
            if (mux != null) try { mux.release(); } catch (RuntimeException ignored) { }
        }
    }

    private static int find(MediaExtractor ex, String prefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) return i;
        }
        return -1;
    }

    private static int bufferSize(MediaFormat f) {
        int s = 8 << 20;
        if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) s = Math.max(s, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
        return s;
    }

    private static int flags(MediaExtractor ex) {
        return (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
    }
}
