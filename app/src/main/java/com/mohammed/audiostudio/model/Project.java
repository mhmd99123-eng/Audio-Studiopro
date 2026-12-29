package com.mohammed.audiostudio.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

public final class Project {
    public static final int SAMPLE_RATE = 48000;

    public String id;
    public String name;
    public long created, modified;
    public final int sampleRate = SAMPLE_RATE;
    public final List<Track> tracks = new ArrayList<>();
    public final List<Marker> markers = new ArrayList<>();
    /** Recording over a beat: the other tracks always play while recording. */
    public boolean beatMode;

    /** Voice identity settings last used in this project, and its secret contour seed. */
    public float voicePitch = -2f, voiceFormant = 0.92f, voiceVariation = 0.4f, voiceTilt = 0f;
    public long voiceSeed;
    /** Autotune: scale (-1 = not chosen yet), tonic (0 = C), tuning in cents, strength and naturalness. */
    public int tuneScale = -1, tuneRoot;
    public float tuneCents, tuneStrength = 0.85f, tuneNatural = 0.7f;
    public float denoiseStrength = 0.9f;
    /** Learned noise print (dB per frequency bin), or null. */
    public float[] noiseProfile;
    /** More noise samples, when the noise changes along the recording. */
    public final java.util.List<float[]> noiseMore = new java.util.ArrayList<>();
    /** When the project came from a video: its length in samples (0 = not a video) and its name. */
    public long videoLength;
    public String videoName;

    public boolean isVideo() { return videoLength > 0; }

    public static Project create(String name) {
        Project p = new Project();
        p.id = Ids.next();
        p.name = name;
        p.created = p.modified = System.currentTimeMillis();
        p.voiceSeed = new Random().nextLong();
        p.addTrack("مسار 1");
        return p;
    }

    public Track addTrack(String trackName) {
        Track t = new Track();
        t.id = Ids.next();
        t.name = trackName;
        tracks.add(t);
        return t;
    }

    public String nextTrackName() {
        int n = tracks.size() + 1;
        while (true) {
            String candidate = "مسار " + n;
            boolean used = false;
            for (Track t : tracks) if (candidate.equals(t.name)) { used = true; break; }
            if (!used) return candidate;
            n++;
        }
    }

    /** Length of the project. Looping tracks do not count, unless nothing else has audio. */
    public long duration() {
        long e = 0, loops = 0;
        for (Track t : tracks) {
            if (t.loop) loops = Math.max(loops, t.end());
            else e = Math.max(e, t.end());
        }
        return e > 0 ? e : loops;
    }

    public boolean hasLoops() {
        for (Track t : tracks) if (t.loop && !t.clips.isEmpty()) return true;
        return false;
    }

    public boolean anySolo() {
        for (Track t : tracks) if (t.solo) return true;
        return false;
    }

    public boolean audible(Track t) {
        if (t.mute) return false;
        return !anySolo() || t.solo;
    }

    public Set<String> usedSources() {
        Set<String> s = new HashSet<>();
        for (Track t : tracks) for (Clip c : t.clips) {
            s.add(c.src);
            for (Clip.Alt a : c.validAlts()) s.add(a.src);
        }
        return s;
    }

    public JSONArray tracksJson() throws JSONException {
        JSONArray a = new JSONArray();
        for (Track t : tracks) a.put(t.toJson());
        return a;
    }

    public void setTracks(JSONArray a) {
        tracks.clear();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) tracks.add(Track.fromJson(o));
        }
    }

    public JSONArray markersJson() throws JSONException {
        JSONArray a = new JSONArray();
        for (Marker m : markers) a.put(m.toJson());
        return a;
    }

    public void setMarkers(JSONArray a) {
        markers.clear();
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) markers.add(Marker.fromJson(o));
        }
        sortMarkers();
    }

    public void sortMarkers() { java.util.Collections.sort(markers, (x, y) -> Long.compare(x.pos, y.pos)); }

    /** Everything undo/redo restores. */
    public JSONObject editState() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("tracks", tracksJson());
        o.put("markers", markersJson());
        return o;
    }

    public void setEditState(JSONObject o) {
        JSONArray t = o.optJSONArray("tracks");
        if (t != null) setTracks(t);
        setMarkers(o.optJSONArray("markers"));
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("version", 1);
        o.put("id", id); o.put("name", name); o.put("created", created); o.put("modified", modified);
        o.put("sampleRate", sampleRate);
        o.put("tracks", tracksJson());
        o.put("markers", markersJson());
        o.put("beatMode", beatMode);
        JSONObject v = new JSONObject();
        v.put("pitch", voicePitch); v.put("formant", voiceFormant); v.put("variation", voiceVariation);
        v.put("tilt", voiceTilt); v.put("seed", voiceSeed);
        o.put("voice", v);
        if (tuneScale >= 0) {
            JSONObject tn = new JSONObject();
            tn.put("scale", tuneScale); tn.put("root", tuneRoot); tn.put("cents", tuneCents);
            tn.put("strength", tuneStrength); tn.put("natural", tuneNatural);
            o.put("tune", tn);
        }
        o.put("denoiseStrength", denoiseStrength);
        if (noiseProfile != null) {
            o.put("noiseProfile", profileJson(noiseProfile));
            JSONArray more = new JSONArray();
            for (float[] m : noiseMore) more.put(profileJson(m));
            if (more.length() > 0) o.put("noiseMore", more);
        }
        if (videoLength > 0) {
            o.put("videoLength", videoLength);
            o.put("videoName", videoName == null ? "" : videoName);
        }
        return o;
    }

    private static JSONArray profileJson(float[] db) throws JSONException {
        JSONArray a = new JSONArray();
        for (float v : db) a.put(Math.round(v * 100) / 100.0);
        return a;
    }

    private static float[] profile(JSONArray a) {
        float[] db = new float[a.length()];
        for (int i = 0; i < db.length; i++) db[i] = (float) a.optDouble(i, -120);
        return db;
    }

    public static Project fromJson(JSONObject o) {
        Project p = new Project();
        p.id = o.optString("id", Ids.next());
        p.name = o.optString("name", "مشروع");
        p.created = o.optLong("created", System.currentTimeMillis());
        p.modified = o.optLong("modified", p.created);
        JSONArray a = o.optJSONArray("tracks");
        if (a != null) p.setTracks(a);
        p.setMarkers(o.optJSONArray("markers"));
        p.beatMode = o.optBoolean("beatMode");
        JSONObject v = o.optJSONObject("voice");
        if (v != null) {
            p.voicePitch = (float) v.optDouble("pitch", p.voicePitch);
            p.voiceFormant = (float) v.optDouble("formant", p.voiceFormant);
            p.voiceVariation = (float) v.optDouble("variation", p.voiceVariation);
            p.voiceTilt = (float) v.optDouble("tilt", p.voiceTilt);
            p.voiceSeed = v.optLong("seed", new Random().nextLong());
        } else p.voiceSeed = new Random().nextLong();
        JSONObject tn = o.optJSONObject("tune");
        if (tn != null) {
            p.tuneScale = tn.optInt("scale", -1);
            p.tuneRoot = Math.floorMod(tn.optInt("root"), 12);
            p.tuneCents = (float) tn.optDouble("cents", 0);
            p.tuneStrength = (float) tn.optDouble("strength", p.tuneStrength);
            p.tuneNatural = (float) tn.optDouble("natural", p.tuneNatural);
        }
        p.denoiseStrength = (float) o.optDouble("denoiseStrength", p.denoiseStrength);
        JSONArray np = o.optJSONArray("noiseProfile");
        if (np != null && np.length() > 0) p.noiseProfile = profile(np);
        JSONArray more = o.optJSONArray("noiseMore");
        for (int i = 0; more != null && i < more.length(); i++) {
            JSONArray m = more.optJSONArray(i);
            if (m != null && np != null && m.length() == np.length()) p.noiseMore.add(profile(m));
        }
        p.videoLength = o.optLong("videoLength", 0);
        p.videoName = o.optString("videoName", null);
        if (p.tracks.isEmpty()) p.addTrack("مسار 1");
        return p;
    }
}
