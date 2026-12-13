package com.mohammed.audiostudio.audio;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Playback and recording. One instance per open editor. */
public final class AudioEngine {
    public enum State { IDLE, PLAYING, RECORDING }

    public interface Listener {
        void onStateChanged(State state);
        void onLevel(float peak);
        void onError(String message);
    }

    /** Result of a finished recording. */
    public static final class Take {
        public final String trackId, sourceId;
        public final long start, length;
        /** Other tracks were playing while this was recorded (needs latency compensation). */
        public final boolean withPlayback;

        Take(String trackId, String sourceId, long start, long length, boolean withPlayback) {
            this.trackId = trackId; this.sourceId = sourceId; this.start = start; this.length = length;
            this.withPlayback = withPlayback;
        }
    }

    public static final int SR = Project.SAMPLE_RATE;
    private static final int BLOCK = 1024;

    private final Sources sources;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile List<Track> snapshot = Collections.emptyList();
    private volatile long duration;
    private volatile boolean hasLoops;
    private volatile Listener listener;

    private volatile State state = State.IDLE;
    private volatile long position;

    // Playback
    private Thread playThread;
    private volatile boolean playRun;
    private volatile AudioTrack track;
    private volatile long playStart;
    private volatile String excludeTrack;
    private volatile boolean stopAtEnd = true;

    // Recording
    private Thread recThread;
    private volatile boolean recRun;
    private volatile SourceWriter writer;
    private volatile long recStart;
    private volatile String recTrackId;
    private volatile String recError;
    private volatile AudioRecord currentRec;
    private volatile long prerollLeft;
    private volatile boolean recWithPlayback;

    public AudioEngine(Sources sources) { this.sources = sources; }

    public void setListener(Listener l) { listener = l; }

    /** Call after every project change so the audio thread sees a consistent copy. */
    public void projectChanged(Project p) {
        List<Track> copy = new ArrayList<>();
        for (Track t : p.tracks) copy.add(t.copy());
        snapshot = Collections.unmodifiableList(copy);
        duration = p.duration();
        hasLoops = p.hasLoops();
    }

    public State state() { return state; }

    public boolean isBusy() { return state != State.IDLE; }

    /** Current playhead in samples. */
    public long position() {
        if (state == State.RECORDING) {
            SourceWriter w = writer;
            return recStart + (w == null ? 0 : w.length());
        }
        if (state == State.PLAYING) {
            AudioTrack t = track;
            if (t != null) {
                try {
                    long head = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                    return playStart + head;
                } catch (IllegalStateException ignored) { }
            }
        }
        return position;
    }

    public void seek(long pos) {
        if (state != State.IDLE) return;
        position = Math.max(0, pos);
    }

    /** The input the system actually routed the recording to, or null. */
    public AudioDeviceInfo routedInput() {
        AudioRecord r = currentRec;
        if (r == null) return null;
        try { return r.getRoutedDevice(); } catch (RuntimeException e) { return null; }
    }

    public String recordingTrackId() { return state == State.RECORDING ? recTrackId : null; }

    public long recordingStart() { return recStart; }

    public String recordingSourceId() {
        SourceWriter w = writer;
        return w == null ? null : w.id();
    }

    // ------------------------------------------------------------------ playback

    public void play() { play(position, null, true); }

    private void play(long from, String exclude, boolean stopAtProjectEnd) {
        if (state == State.PLAYING) return;
        int min = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT);
        int bytes = Math.max(min * 2, BLOCK * 4 * 4);
        AudioTrack t;
        try {
            t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(SR)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(bytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
        } catch (RuntimeException e) {
            error("تعذّر تشغيل الصوت: " + e.getMessage());
            return;
        }
        track = t;
        playStart = from;
        excludeTrack = exclude;
        stopAtEnd = stopAtProjectEnd;
        playRun = true;
        if (state == State.IDLE) setState(State.PLAYING);
        final List<Track> tracks = snapshot;
        playThread = new Thread(() -> playLoop(t, from, tracks), "playback");
        playThread.start();
    }

    private void playLoop(AudioTrack t, long from, List<Track> initial) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        Mixer mixer = new Mixer(sources);
        float[] buf = new float[BLOCK];
        long pos = from;
        try {
            t.play();
            while (playRun) {
                List<Track> tracks = snapshot;
                if (tracks != initial && state == State.PLAYING) initial = tracks;
                mixer.renderMix(initial, pos, buf, BLOCK, excludeTrack);
                for (int i = 0; i < BLOCK; i++) buf[i] = Dsp.softClip(buf[i]);
                int w = t.write(buf, 0, BLOCK, AudioTrack.WRITE_BLOCKING);
                if (w < 0) break;
                pos += BLOCK;
                if (stopAtEnd && !hasLoops && pos > duration + SR / 5) {
                    // Let the buffer drain, then stop.
                    main.post(this::stop);
                    break;
                }
            }
        } catch (RuntimeException e) {
            error("خطأ في التشغيل: " + e.getMessage());
        }
    }

    private void stopPlayback() {
        playRun = false;
        Thread th = playThread;
        AudioTrack t = track;
        long pos = position();
        if (t != null) {
            try { t.pause(); t.flush(); } catch (RuntimeException ignored) { }
        }
        if (th != null) {
            try { th.join(1500); } catch (InterruptedException ignored) { }
        }
        if (t != null) {
            try { t.stop(); } catch (RuntimeException ignored) { }
            t.release();
        }
        track = null;
        playThread = null;
        position = pos;
    }

    /** Stop playback or recording. Returns the finished take when recording, else null. */
    public Take stop() {
        Take take = null;
        if (state == State.RECORDING) take = stopRecording();
        else if (state == State.PLAYING) stopPlayback();
        setState(State.IDLE);
        return take;
    }

    // ------------------------------------------------------------------ recording

    /**
     * Start recording onto a track at a timeline position.
     *
     * @param audioSource  MediaRecorder.AudioSource value
     * @param device       preferred input device or null
     * @param playOthers   play the other tracks while recording
     */
    @SuppressLint("MissingPermission")
    public boolean record(Track target, long at, int audioSource, AudioDeviceInfo device, boolean playOthers) {
        return record(target, at, audioSource, device, playOthers, 0);
    }

    /** Samples of count-in still to go before the take really starts. */
    public long prerollRemaining() { return state == State.RECORDING ? prerollLeft : 0; }

    /**
     * @param preroll count-in in samples: the other tracks start this much earlier and the first
     *                preroll samples from the mic are thrown away.
     */
    @SuppressLint("MissingPermission")
    public boolean record(Track target, long at, int audioSource, AudioDeviceInfo device, boolean playOthers, int preroll) {
        if (state != State.IDLE) stop();
        AudioRecord rec = createRecorder(audioSource, true);
        boolean isFloat = true;
        if (rec == null) { rec = createRecorder(audioSource, false); isFloat = false; }
        if (rec == null && audioSource != android.media.MediaRecorder.AudioSource.MIC) {
            // Some phones do not offer the raw or performance source: fall back to the normal mic.
            audioSource = android.media.MediaRecorder.AudioSource.MIC;
            rec = createRecorder(audioSource, true);
            isFloat = true;
            if (rec == null) { rec = createRecorder(audioSource, false); isFloat = false; }
        }
        if (rec == null) {
            error("تعذّر فتح المايك. تأكد من السماح للتطبيق باستخدام المايك.");
            return false;
        }
        if (device != null) rec.setPreferredDevice(device);
        String id = Ids.next();
        SourceWriter w;
        try {
            w = sources.newWriter(id);
        } catch (IOException e) {
            rec.release();
            error("تعذّر إنشاء ملف التسجيل: " + e.getMessage());
            return false;
        }
        writer = w;
        sources.setLive(id, w);
        recStart = Math.max(0, at);
        recTrackId = target.id;
        recError = null;
        prerollLeft = Math.max(0, preroll);
        recWithPlayback = playOthers;
        recRun = true;
        setState(State.RECORDING);
        final AudioRecord r = rec;
        currentRec = rec;
        final boolean f = isFloat;
        recThread = new Thread(() -> recordLoop(r, w, f), "record");
        recThread.start();
        if (playOthers) play(recStart - prerollLeft, target.id, false);
        return true;
    }

    @SuppressLint("MissingPermission")
    private AudioRecord createRecorder(int source, boolean useFloat) {
        int enc = useFloat ? AudioFormat.ENCODING_PCM_FLOAT : AudioFormat.ENCODING_PCM_16BIT;
        int min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, enc);
        if (min <= 0) return null;
        try {
            AudioRecord r = new AudioRecord(source, SR, AudioFormat.CHANNEL_IN_MONO, enc, Math.max(min * 4, SR));
            if (r.getState() != AudioRecord.STATE_INITIALIZED) { r.release(); return null; }
            return r;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void recordLoop(AudioRecord r, SourceWriter w, boolean isFloat) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        float[] fb = new float[BLOCK];
        short[] sb = isFloat ? null : new short[BLOCK];
        long lastLevel = 0;
        float peak = 0f;
        try {
            r.startRecording();
            while (recRun) {
                int n;
                if (isFloat) n = r.read(fb, 0, BLOCK, AudioRecord.READ_BLOCKING);
                else {
                    n = r.read(sb, 0, BLOCK);
                    for (int i = 0; i < Math.max(0, n); i++) fb[i] = sb[i] / 32768f;
                }
                if (n < 0) { recError = "انقطع المايك (" + n + ")"; break; }
                if (n == 0) continue;
                int off = 0;
                if (prerollLeft > 0) {
                    off = (int) Math.min(n, prerollLeft);
                    prerollLeft -= off;
                }
                if (n - off > 0) w.write(fb, off, n - off);
                for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs(fb[i]));
                long now = System.currentTimeMillis();
                if (now - lastLevel > 40) {
                    final float p = peak;
                    peak = 0f;
                    lastLevel = now;
                    main.post(() -> { Listener l = listener; if (l != null) l.onLevel(p); });
                }
            }
        } catch (IOException | RuntimeException e) {
            recError = "خطأ أثناء التسجيل: " + e.getMessage();
        } finally {
            currentRec = null;
            try { r.stop(); } catch (RuntimeException ignored) { }
            r.release();
        }
        if (recError != null) main.post(() -> { if (state == State.RECORDING) { Take t = stop(); deliverOrphan(t); } });
    }

    private volatile java.util.function.Consumer<Take> orphanHandler;

    /** Receives takes that ended on their own (mic error). */
    public void setOrphanHandler(java.util.function.Consumer<Take> h) { orphanHandler = h; }

    private void deliverOrphan(Take t) {
        String e = recError;
        if (e != null) error(e);
        java.util.function.Consumer<Take> h = orphanHandler;
        if (h != null && t != null) h.accept(t);
    }

    private Take stopRecording() {
        if (track != null) stopPlayback();
        recRun = false;
        Thread th = recThread;
        if (th != null) {
            try { th.join(3000); } catch (InterruptedException ignored) { }
        }
        recThread = null;
        SourceWriter w = writer;
        Take take = null;
        if (w != null) {
            try { w.close(); } catch (IOException e) { error("تعذّر حفظ التسجيل: " + e.getMessage()); }
            sources.setLive(w.id(), null);
            long len = w.length();
            position = recStart + len;
            if (len > 0) take = new Take(recTrackId, w.id(), recStart, len, recWithPlayback);
            prerollLeft = 0;
        }
        writer = null;
        return take;
    }

    // ------------------------------------------------------------------ misc

    private void setState(State s) {
        state = s;
        main.post(() -> { Listener l = listener; if (l != null) l.onStateChanged(s); });
    }

    private void error(String msg) {
        main.post(() -> { Listener l = listener; if (l != null) l.onError(msg); });
    }

    public void release() {
        stop();
        listener = null;
    }
}
