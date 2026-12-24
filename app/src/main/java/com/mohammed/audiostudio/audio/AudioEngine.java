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
        /** Recording on a chosen part: [punchFrom, punchTo), or -1. Looped: one take per pass. */
        public long punchFrom = -1, punchTo = -1;
        public boolean loop;

        Take(String trackId, String sourceId, long start, long length, boolean withPlayback) {
            this.trackId = trackId; this.sourceId = sourceId; this.start = start; this.length = length;
            this.withPlayback = withPlayback;
        }
    }

    /** How a recording runs. */
    public static final class RecordOptions {
        /** Play the other tracks (beat) while recording. */
        public boolean playOthers;
        /** Count-in in samples. */
        public int preroll;
        /** Hear yourself in the headphones. */
        public boolean monitor;
        /** Record only the part [punchFrom, punchTo) of the track; -1 = normal recording. */
        public long punchFrom = -1, punchTo = -1;
        /** Keep going round the part, one take per pass, until stopped. */
        public boolean loop;
        /** Extra samples to record after punchTo before stopping by itself. */
        public int tail;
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

    // Punch and loop recording
    private volatile long punchFrom = -1, punchTo = -1;
    private volatile boolean loopRec;
    private volatile long autoStopAt;
    private volatile boolean autoStopped;
    /** Track heard everywhere except inside [punchFrom, punchTo) while recording it. */
    private volatile String partialTrack;
    /** Play nothing from the project (recording with only your own voice in the headphones). */
    private volatile boolean silentMix;

    // Headphones: your own voice (monitor) and the level of what plays (cue). Only while recording.
    private volatile boolean monitoring;
    private volatile float monitorGain = 1f, cueGain = 1f;
    private final float[] ring = new float[16384];
    private volatile long ringW, ringR;
    private static final int SMALL = 256;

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
            long len = w == null ? 0 : w.length();
            if (loopRec && punchTo > punchFrom) return punchFrom + len % (punchTo - punchFrom);
            return recStart + len;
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

    /** Recording round a part: the take currently being sung starts this far into the file. */
    public long liveOffset(long len) {
        if (state != State.RECORDING || !loopRec || punchTo <= punchFrom) return 0;
        long l = punchTo - punchFrom;
        return len / l * l;
    }

    /** Looped recording: number of the pass being sung (1 = first). */
    public int livePass() {
        SourceWriter w = writer;
        if (state != State.RECORDING || !loopRec || w == null || punchTo <= punchFrom) return 0;
        return (int) (w.length() / (punchTo - punchFrom)) + 1;
    }

    public boolean isPunching() { return state == State.RECORDING && punchFrom >= 0; }

    /** Your voice in the headphones while recording. Can change during the take. */
    public void setMonitorGain(float db) { monitorGain = Dsp.dbToGain(db); }

    /** The beat and other tracks in the headphones while recording. Not in the export. */
    public void setCueGain(float db) { cueGain = Dsp.dbToGain(db); }

    public boolean isMonitoring() { return state == State.RECORDING && monitoring; }

    /** Turn hearing yourself on or off during a take that already hears it. */
    public void setMonitorLive(boolean on) { if (state == State.RECORDING && track != null) monitoring = on; }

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
        float[] buf = new float[BLOCK], seg = new float[BLOCK], part = new float[BLOCK];
        long count = from;          // runs on; mapped onto the timeline (loops go round the part)
        boolean primed = false;
        try {
            t.play();
            while (playRun) {
                List<Track> tracks = snapshot;
                if (tracks != initial && state == State.PLAYING) initial = tracks;
                boolean rec = state == State.RECORDING;
                // Hearing yourself: small steps, so your voice comes back quickly.
                int n = rec && monitoring ? SMALL : BLOCK;
                int done = 0;
                while (done < n) {
                    long pos = timeline(count + done);
                    int len = n - done;
                    if (loopRec && punchTo > punchFrom && pos >= punchFrom) len = (int) Math.min(len, punchTo - pos);
                    if (rec && silentMix) java.util.Arrays.fill(seg, 0, len, 0f);
                    else mixer.renderMix(initial, pos, seg, len, excludeTrack);
                    String pt = partialTrack;
                    if (rec && pt != null) addPartial(mixer, initial, pt, pos, seg, part, len);
                    System.arraycopy(seg, 0, buf, done, len);
                    done += len;
                }
                if (rec && cueGain != 1f) for (int i = 0; i < n; i++) buf[i] *= cueGain;
                if (rec && monitoring) {
                    long w = ringW, r = ringR, avail = w - r;
                    // Keep the delay short: when the mic got ahead, skip to the newest sound.
                    if (avail > SMALL * 3) { r = w - SMALL; avail = SMALL; }
                    if (!primed && avail >= SMALL) primed = true;
                    if (primed) {
                        int k = (int) Math.min(n, avail);
                        float g = monitorGain;
                        for (int i = 0; i < k; i++) buf[i] += ring[(int) ((r + i) & (ring.length - 1))] * g;
                        ringR = r + k;
                    }
                }
                for (int i = 0; i < n; i++) buf[i] = Dsp.softClip(buf[i]);
                int w = t.write(buf, 0, n, AudioTrack.WRITE_BLOCKING);
                if (w < 0) break;
                count += n;
                if (stopAtEnd && !hasLoops && count > duration + SR / 5) {
                    // Let the buffer drain, then stop.
                    main.post(this::stop);
                    break;
                }
            }
        } catch (RuntimeException e) {
            error("خطأ في التشغيل: " + e.getMessage());
        }
    }

    /** Position on the timeline: while recording round a part, after its end it goes back to its start. */
    private long timeline(long count) {
        if (!loopRec || punchTo <= punchFrom || count < punchTo) return count;
        long l = punchTo - punchFrom;
        return punchFrom + (count - punchFrom) % l;
    }

    /** The recorded track itself: heard before and after the part being re-recorded, silent inside it. */
    private void addPartial(Mixer mixer, List<Track> tracks, String id, long pos, float[] out, float[] tmp, int n) {
        Track tr = null;
        boolean anySolo = false;
        for (Track x : tracks) { if (x.id.equals(id)) tr = x; if (x.solo) anySolo = true; }
        if (tr == null || tr.mute || (anySolo && !tr.solo)) return;
        long a = punchFrom, b = punchTo;
        int ramp = SR / 200;
        if (pos + n <= a - ramp || pos >= b + ramp) { mixer.addTrack(tr, pos, out, n, Dsp.dbToGain(tr.gainDb)); return; }
        for (int i = 0; i < n; i++) tmp[i] = 0f;
        mixer.addTrack(tr, pos, tmp, n, Dsp.dbToGain(tr.gainDb));
        for (int i = 0; i < n; i++) {
            long p = pos + i;
            float g;
            if (p >= a && p < b) g = 0f;
            else if (p < a) g = Math.min(1f, (float) (a - p) / ramp);
            else g = Math.min(1f, (float) (p - b + 1) / ramp);
            out[i] += tmp[i] * g;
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
        RecordOptions o = new RecordOptions();
        o.playOthers = playOthers;
        o.preroll = preroll;
        return record(target, at, audioSource, device, o);
    }

    @SuppressLint("MissingPermission")
    public boolean record(Track target, long at, int audioSource, AudioDeviceInfo device, RecordOptions o) {
        if (state != State.IDLE) stop();
        boolean playOthers = o.playOthers;
        int preroll = o.preroll;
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
        boolean punch = o.punchFrom >= 0 && o.punchTo > o.punchFrom;
        recStart = punch ? o.punchFrom : Math.max(0, at);
        recTrackId = target.id;
        recError = null;
        prerollLeft = Math.max(0, preroll);
        punchFrom = punch ? o.punchFrom : -1;
        punchTo = punch ? o.punchTo : -1;
        loopRec = punch && o.loop;
        autoStopAt = punch && !o.loop ? (o.punchTo - o.punchFrom) + Math.max(0, o.tail) : 0;
        autoStopped = false;
        partialTrack = punch ? target.id : null;
        // You hear your timing against the track itself before the part: it counts as playback.
        recWithPlayback = playOthers || punch;
        ringW = 0;
        ringR = 0;
        boolean listen = playOthers || punch || o.monitor;
        monitoring = o.monitor;
        recRun = true;
        setState(State.RECORDING);
        final AudioRecord r = rec;
        currentRec = rec;
        final boolean f = isFloat;
        recThread = new Thread(() -> recordLoop(r, w, f), "record");
        recThread.start();
        // The track being recorded is left out (a part adds it back around the part). When only
        // your own voice is wanted, nothing else plays.
        silentMix = !playOthers && !punch;
        if (listen) play(recStart - prerollLeft, target.id, false);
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
        // Hearing yourself: read the mic in small steps so it reaches the headphones sooner.
        final int chunk = monitoring ? SMALL : BLOCK;
        long lastLevel = 0;
        float peak = 0f;
        try {
            r.startRecording();
            while (recRun) {
                int n;
                if (isFloat) n = r.read(fb, 0, chunk, AudioRecord.READ_BLOCKING);
                else {
                    n = r.read(sb, 0, chunk);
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
                if (monitoring) {
                    long rw = ringW;
                    for (int i = 0; i < n; i++) ring[(int) ((rw + i) & (ring.length - 1))] = fb[i];
                    ringW = rw + n;
                }
                if (autoStopAt > 0 && !autoStopped && w.length() >= autoStopAt) {
                    // The part is done: stop by itself and keep the take.
                    autoStopped = true;
                    main.post(() -> { if (state == State.RECORDING) { Take t = stop(); deliverOrphan(t); } });
                }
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
            if (len > 0) {
                take = new Take(recTrackId, w.id(), recStart, len, recWithPlayback);
                take.punchFrom = punchFrom;
                take.punchTo = punchTo;
                take.loop = loopRec;
                if (punchFrom >= 0) position = punchFrom;
            }
            prerollLeft = 0;
        }
        writer = null;
        punchFrom = -1;
        punchTo = -1;
        loopRec = false;
        autoStopAt = 0;
        partialTrack = null;
        monitoring = false;
        silentMix = false;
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
