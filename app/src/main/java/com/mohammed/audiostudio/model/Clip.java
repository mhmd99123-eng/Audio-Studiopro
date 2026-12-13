package com.mohammed.audiostudio.model;

import org.json.JSONException;
import org.json.JSONObject;

/** A region of a source file placed on a track. All positions are in samples. */
public final class Clip {
    public String id;
    /** Source id (file name without extension in the project's sources folder). */
    public String src;
    public long srcStart;
    public long length;
    /** Position on the timeline. */
    public long start;
    public float gainDb;
    public int fadeIn, fadeOut;

    public long end() { return start + length; }

    public Clip copy() {
        Clip c = new Clip();
        c.id = id; c.src = src; c.srcStart = srcStart; c.length = length; c.start = start;
        c.gainDb = gainDb; c.fadeIn = fadeIn; c.fadeOut = fadeOut;
        return c;
    }

    /** Keep fades inside the clip. */
    public void clampFades() {
        long max = Math.max(0, length / 2);
        fadeIn = (int) Math.max(0, Math.min(fadeIn, max));
        fadeOut = (int) Math.max(0, Math.min(fadeOut, max));
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id); o.put("src", src); o.put("srcStart", srcStart); o.put("length", length);
        o.put("start", start); o.put("gainDb", gainDb); o.put("fadeIn", fadeIn); o.put("fadeOut", fadeOut);
        return o;
    }

    static Clip fromJson(JSONObject o) {
        Clip c = new Clip();
        c.id = o.optString("id", Ids.next());
        c.src = o.optString("src");
        c.srcStart = o.optLong("srcStart");
        c.length = o.optLong("length");
        c.start = o.optLong("start");
        c.gainDb = (float) o.optDouble("gainDb", 0);
        c.fadeIn = o.optInt("fadeIn");
        c.fadeOut = o.optInt("fadeOut");
        return c;
    }
}
