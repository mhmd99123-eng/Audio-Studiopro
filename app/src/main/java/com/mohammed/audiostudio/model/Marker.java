package com.mohammed.audiostudio.model;

import org.json.JSONException;
import org.json.JSONObject;

/** A named point on the timeline. */
public final class Marker {
    public String id;
    public long pos;
    public String label;

    public Marker copy() {
        Marker m = new Marker();
        m.id = id; m.pos = pos; m.label = label;
        return m;
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id); o.put("pos", pos); o.put("label", label);
        return o;
    }

    static Marker fromJson(JSONObject o) {
        Marker m = new Marker();
        m.id = o.optString("id", Ids.next());
        m.pos = o.optLong("pos");
        m.label = o.optString("label", "");
        return m;
    }
}
