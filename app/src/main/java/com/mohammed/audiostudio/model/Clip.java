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
    /** Number of this take when it came from a loop or punch recording (0 = none). */
    public int takeNo;
    /** Other takes of the same part. Null when there are none. */
    public java.util.List<Alt> alts;

    /**
     * Another take of the same part. It reads from src at this clip's srcStart + delta, which
     * stays right when the clip is trimmed or split. It only belongs to this clip while the clip
     * still reads from base (an effect that renders new audio leaves the takes behind).
     */
    public static final class Alt {
        public String src, base;
        public long delta;
        public int no;

        Alt copy() { Alt a = new Alt(); a.src = src; a.base = base; a.delta = delta; a.no = no; return a; }
    }

    /** The other takes that still fit this clip, in the order they were sung. */
    public java.util.List<Alt> validAlts() {
        java.util.List<Alt> out = new java.util.ArrayList<>();
        if (alts != null) for (Alt a : alts) if (a.base != null && a.base.equals(src) && a.src != null) out.add(a);
        out.sort((x, y) -> Integer.compare(x.no, y.no));
        return out;
    }

    /** Make another take the one that plays; the current one becomes a take to go back to. */
    public void useAlt(Alt a) {
        java.util.List<Alt> valid = validAlts();
        if (!valid.contains(a)) return;
        String oldSrc = src;
        long oldStart = srcStart;
        int oldNo = takeNo;
        long newStart = srcStart + a.delta;
        java.util.List<Alt> next = new java.util.ArrayList<>();
        for (Alt o : valid) {
            if (o == a) continue;
            Alt n = o.copy();
            n.delta = oldStart + o.delta - newStart;
            n.base = a.src;
            next.add(n);
        }
        Alt back = new Alt();
        back.src = oldSrc; back.base = a.src; back.delta = oldStart - newStart; back.no = oldNo;
        next.add(back);
        src = a.src;
        srcStart = newStart;
        takeNo = a.no;
        alts = next;
    }

    public long end() { return start + length; }

    public Clip copy() {
        Clip c = new Clip();
        c.id = id; c.src = src; c.srcStart = srcStart; c.length = length; c.start = start;
        c.gainDb = gainDb; c.fadeIn = fadeIn; c.fadeOut = fadeOut;
        c.takeNo = takeNo;
        if (alts != null) { c.alts = new java.util.ArrayList<>(); for (Alt a : alts) c.alts.add(a.copy()); }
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
        if (takeNo > 0) o.put("takeNo", takeNo);
        java.util.List<Alt> v = validAlts();
        if (!v.isEmpty()) {
            org.json.JSONArray a = new org.json.JSONArray();
            for (Alt t : v) {
                JSONObject j = new JSONObject();
                j.put("src", t.src); j.put("base", t.base); j.put("delta", t.delta); j.put("no", t.no);
                a.put(j);
            }
            o.put("alts", a);
        }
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
        c.takeNo = o.optInt("takeNo");
        org.json.JSONArray a = o.optJSONArray("alts");
        if (a != null && a.length() > 0) {
            c.alts = new java.util.ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject j = a.optJSONObject(i);
                if (j == null) continue;
                Alt t = new Alt();
                t.src = j.optString("src"); t.base = j.optString("base"); t.delta = j.optLong("delta"); t.no = j.optInt("no");
                c.alts.add(t);
            }
        }
        return c;
    }
}
