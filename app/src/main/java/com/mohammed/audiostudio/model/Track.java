package com.mohammed.audiostudio.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class Track {
    public String id;
    public String name;
    public float gainDb;
    public boolean mute, solo;
    /** Turn this track down automatically while the other tracks have voice. */
    public boolean duck;
    public float duckDb = -12f;
    public final List<Clip> clips = new ArrayList<>();

    public void sort() { Collections.sort(clips, (a, b) -> Long.compare(a.start, b.start)); }

    public long end() {
        long e = 0;
        for (Clip c : clips) e = Math.max(e, c.end());
        return e;
    }

    public long firstStart() {
        long s = Long.MAX_VALUE;
        for (Clip c : clips) s = Math.min(s, c.start);
        return clips.isEmpty() ? 0 : s;
    }

    public Clip find(String clipId) {
        for (Clip c : clips) if (c.id.equals(clipId)) return c;
        return null;
    }

    public Track copy() {
        Track t = new Track();
        t.id = id; t.name = name; t.gainDb = gainDb; t.mute = mute; t.solo = solo;
        t.duck = duck; t.duckDb = duckDb;
        for (Clip c : clips) t.clips.add(c.copy());
        return t;
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id); o.put("name", name); o.put("gainDb", gainDb); o.put("mute", mute); o.put("solo", solo);
        o.put("duck", duck); o.put("duckDb", duckDb);
        JSONArray a = new JSONArray();
        for (Clip c : clips) a.put(c.toJson());
        o.put("clips", a);
        return o;
    }

    static Track fromJson(JSONObject o) {
        Track t = new Track();
        t.id = o.optString("id", Ids.next());
        t.name = o.optString("name", "مسار");
        t.gainDb = (float) o.optDouble("gainDb", 0);
        t.mute = o.optBoolean("mute");
        t.solo = o.optBoolean("solo");
        t.duck = o.optBoolean("duck");
        t.duckDb = (float) o.optDouble("duckDb", -12);
        JSONArray a = o.optJSONArray("clips");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.optJSONObject(i);
            if (c != null) t.clips.add(Clip.fromJson(c));
        }
        t.sort();
        return t;
    }
}
