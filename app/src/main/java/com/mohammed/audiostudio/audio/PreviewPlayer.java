package com.mohammed.audiostudio.audio;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import com.mohammed.audiostudio.dsp.Dsp;
import com.mohammed.audiostudio.model.Project;

/** Plays a short buffer (effect previews). */
public final class PreviewPlayer {
    private AudioTrack track;

    public synchronized void play(float[] samples) {
        stop();
        if (samples == null || samples.length == 0) return;
        float[] s = new float[samples.length];
        for (int i = 0; i < s.length; i++) s[i] = Dsp.softClip(samples[i]);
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
            track.play();
        } catch (RuntimeException e) {
            stop();
        }
    }

    public synchronized boolean isPlaying() {
        return track != null && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING
                && track.getPlaybackHeadPosition() < track.getBufferSizeInFrames();
    }

    public synchronized void stop() {
        if (track != null) {
            try { track.stop(); } catch (RuntimeException ignored) { }
            track.release();
            track = null;
        }
    }
}
