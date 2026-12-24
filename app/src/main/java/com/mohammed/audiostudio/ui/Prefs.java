package com.mohammed.audiostudio.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaRecorder;

/** App settings. */
public final class Prefs {
    private final SharedPreferences sp;

    public Prefs(Context c) { sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE); }

    /** 0 = normal mic, 1 = raw (no phone processing), 2 = voice performance. */
    public int micMode() { return sp.getInt("micMode", 0); }

    public void micMode(int v) { sp.edit().putInt("micMode", v).apply(); }

    public int audioSource() {
        switch (micMode()) {
            case 1: return MediaRecorder.AudioSource.UNPROCESSED;
            case 2: return MediaRecorder.AudioSource.VOICE_PERFORMANCE;
            default: return MediaRecorder.AudioSource.MIC;
        }
    }

    /** Preferred input device id, or 0 for automatic. */
    public int inputDevice() { return sp.getInt("inputDevice", 0); }

    public void inputDevice(int id) { sp.edit().putInt("inputDevice", id).apply(); }

    /** When recording in the middle of a take, remove everything after the record point. */
    public boolean replaceToEnd() { return sp.getBoolean("replaceToEnd", true); }

    public void replaceToEnd(boolean v) { sp.edit().putBoolean("replaceToEnd", v).apply(); }

    public boolean playOthers() { return sp.getBoolean("playOthers", false); }

    public void playOthers(boolean v) { sp.edit().putBoolean("playOthers", v).apply(); }

    /** Delay between what you hear and what the mic records, in ms (measured or set by hand). */
    public float latencyMs() { return sp.getFloat("latencyMs", 150f); }

    public void latencyMs(float v) { sp.edit().putFloat("latencyMs", v).putBoolean("latencyMeasured", true).apply(); }

    public boolean latencyMeasured() { return sp.getBoolean("latencyMeasured", false); }

    /** Count-in seconds before recording: normal projects and beat projects. */
    public int countdown(boolean beat) { return sp.getInt(beat ? "countBeat" : "countVoice", beat ? 3 : 0); }

    public void countdown(boolean beat, int s) { sp.edit().putInt(beat ? "countBeat" : "countVoice", s).apply(); }

    public String chain() { return sp.getString("chain", null); }

    public void chain(String json) { sp.edit().putString("chain", json).apply(); }

    /** After removing pauses, leave one clip instead of many pieces. */
    public boolean silenceJoin() { return sp.getBoolean("silenceJoin", true); }

    public void silenceJoin(boolean v) { sp.edit().putBoolean("silenceJoin", v).apply(); }

    /** Hear your own voice in the headphones while recording. */
    public boolean monitor() { return sp.getBoolean("monitor", false); }

    public void monitor(boolean v) { sp.edit().putBoolean("monitor", v).apply(); }

    /** Level of your voice in the headphones (dB). */
    public float monitorDb() { return sp.getFloat("monitorDb", 0f); }

    public void monitorDb(float v) { sp.edit().putFloat("monitorDb", v).apply(); }

    /** Level of the beat and other tracks in the headphones while recording (dB). */
    public float cueDb() { return sp.getFloat("cueDb", 0f); }

    public void cueDb(float v) { sp.edit().putFloat("cueDb", v).apply(); }

    public boolean exportWav() { return sp.getBoolean("exportWav", false); }

    public void exportWav(boolean v) { sp.edit().putBoolean("exportWav", v).apply(); }

    public boolean exportLoud() { return sp.getBoolean("exportLoud", true); }

    public void exportLoud(boolean v) { sp.edit().putBoolean("exportLoud", v).apply(); }
}
