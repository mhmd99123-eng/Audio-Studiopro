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

    public boolean exportWav() { return sp.getBoolean("exportWav", false); }

    public void exportWav(boolean v) { sp.edit().putBoolean("exportWav", v).apply(); }

    public boolean exportLoud() { return sp.getBoolean("exportLoud", true); }

    public void exportLoud(boolean v) { sp.edit().putBoolean("exportLoud", v).apply(); }
}
