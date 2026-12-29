package com.mohammed.audiostudio.audio;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.model.Project;

/** Plays a short buffer (effect previews) or a beat on endless loop (beat library). */
public final class PreviewPlayer {
    private AudioTrack track;
    private Thread loopThread;
    private volatile boolean looping;
    private boolean repeat;
    private int from, length;
    private long startedAt;

    /**
     * Plays the source over and over until stop(). Beats are prepared as seamless loops, so the
     * end runs straight into the start. Streams in small pieces, so long beats use no memory.
     */
    public synchronized void playLoop(Sources src, String id, long length) {
        stop();
        if (src == null || length <= 0) return;
        final AudioTrack t;
        try {
            int min = AudioTrack.getMinBufferSize(Project.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_FLOAT);
            t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(Project.SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(Math.max(min, 1) * 4)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
        } catch (RuntimeException e) {
            return;
        }
        track = t;
        looping = true;
        loopThread = new Thread(() -> {
            float[] buf = new float[4096];
            long pos = 0;
            try {
                t.play();
                while (looping) {
                    int got = 0;
                    while (got < buf.length) {
                        int n = (int) Math.min(buf.length - got, length - pos);
                        src.read(id, pos, buf, got, n);
                        got += n;
                        pos += n;
                        if (pos >= length) pos = 0;
                    }
                    for (int i = 0; i < buf.length; i++) buf[i] = Dsp.softClip(buf[i]);
                    int off = 0;
                    while (looping && off < buf.length) {
                        int w = t.write(buf, off, buf.length - off, AudioTrack.WRITE_NON_BLOCKING);
                        if (w < 0) { looping = false; break; }
                        off += w;
                        if (off < buf.length) Thread.sleep(10);
                    }
                }
            } catch (InterruptedException | RuntimeException ignored) {
            }
        }, "beat-preview");
        loopThread.start();
    }

    public void play(float[] samples) { play(samples, 0); }

    /** How far the sound that is playing has come, in samples (0 when nothing plays). */
    public synchronized int position() {
        if (track == null || loopThread != null) return 0;
        long at = from + (System.nanoTime() - startedAt) * Project.SAMPLE_RATE / 1_000_000_000L;
        return (int) (repeat && length > 0 ? at % length : Math.min(length, at));
    }

    /** Plays from sample `at`, so before and after can be compared at the same word. */
    public void play(float[] samples, int at) { play(samples, at, false); }

    /** Plays a short part over and over until stop(), for example a noise sample. */
    public void repeat(float[] samples) { play(samples, 0, true); }

    /** Is repeat() what is playing? */
    public synchronized boolean isRepeating() { return track != null && repeat; }

    private synchronized void play(float[] samples, int at, boolean again) {
        stop();
        if (samples == null || samples.length == 0) return;
        float[] s = new float[samples.length];
        for (int i = 0; i < s.length; i++) s[i] = Dsp.softClip(samples[i]);
        if (again) { Dsp.fadeIn(s, 240); Dsp.fadeOut(s, 240); }   // no click where it starts over
        try {
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(Project.SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(s.length * 4)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            track.write(s, 0, s.length, AudioTrack.WRITE_BLOCKING);
            from = at > 0 && at < s.length ? at : 0;
            length = s.length;
            if (from > 0) track.setPlaybackHeadPosition(from);
            repeat = again;
            if (again) track.setLoopPoints(0, s.length, -1);
            track.play();
            startedAt = System.nanoTime();
        } catch (RuntimeException e) {
            stop();
        }
    }

    public synchronized boolean isPlaying() {
        if (loopThread != null) return looping;
        return track != null && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING && (repeat || position() < length);
    }

    public synchronized void stop() {
        looping = false;
        repeat = false;
        if (loopThread != null) {
            try { loopThread.join(500); } catch (InterruptedException ignored) { }
            loopThread = null;
        }
        if (track != null) {
            try { track.stop(); } catch (RuntimeException ignored) { }
            track.release();
            track = null;
        }
    }
}
