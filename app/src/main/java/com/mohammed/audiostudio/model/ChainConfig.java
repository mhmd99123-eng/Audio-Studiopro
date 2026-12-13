package com.mohammed.audiostudio.model;

import org.json.JSONObject;

/** "Channel chain": the tools applied in one go, in a fixed good order. */
public final class ChainConfig {
    public boolean denoise = true;
    public float denoiseStrength = 0.9f;
    public boolean denoiseUsePrint = false;
    public boolean dereverb = false;
    public float dereverbStrength = 0.5f;
    public boolean silence = true;
    public float silenceMin = 0.8f, silenceKeep = 0.35f;
    public boolean deess = true;
    public float deessStrength = 0.5f;
    public boolean voice = false;
    public boolean broadcast = true;
    public float broadcastAmount = 0.6f;
    public boolean normalize = true;
    /** 0 = -16 LUFS, 1 = -14 LUFS. */
    public int normalizeMode = 0;

    public int steps() {
        int n = 0;
        for (boolean b : new boolean[]{denoise, dereverb, silence, deess, voice, broadcast, normalize}) if (b) n++;
        return n;
    }

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("denoise", denoise); o.put("denoiseStrength", denoiseStrength); o.put("denoiseUsePrint", denoiseUsePrint);
            o.put("dereverb", dereverb); o.put("dereverbStrength", dereverbStrength);
            o.put("silence", silence); o.put("silenceMin", silenceMin); o.put("silenceKeep", silenceKeep);
            o.put("deess", deess); o.put("deessStrength", deessStrength);
            o.put("voice", voice);
            o.put("broadcast", broadcast); o.put("broadcastAmount", broadcastAmount);
            o.put("normalize", normalize); o.put("normalizeMode", normalizeMode);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    public static ChainConfig fromJson(String s) {
        ChainConfig c = new ChainConfig();
        if (s == null) return c;
        try {
            JSONObject o = new JSONObject(s);
            c.denoise = o.optBoolean("denoise", c.denoise);
            c.denoiseStrength = (float) o.optDouble("denoiseStrength", c.denoiseStrength);
            c.denoiseUsePrint = o.optBoolean("denoiseUsePrint", false);
            c.dereverb = o.optBoolean("dereverb", c.dereverb);
            c.dereverbStrength = (float) o.optDouble("dereverbStrength", c.dereverbStrength);
            c.silence = o.optBoolean("silence", c.silence);
            c.silenceMin = (float) o.optDouble("silenceMin", c.silenceMin);
            c.silenceKeep = (float) o.optDouble("silenceKeep", c.silenceKeep);
            c.deess = o.optBoolean("deess", c.deess);
            c.deessStrength = (float) o.optDouble("deessStrength", c.deessStrength);
            c.voice = o.optBoolean("voice", c.voice);
            c.broadcast = o.optBoolean("broadcast", c.broadcast);
            c.broadcastAmount = (float) o.optDouble("broadcastAmount", c.broadcastAmount);
            c.normalize = o.optBoolean("normalize", c.normalize);
            c.normalizeMode = o.optInt("normalizeMode", c.normalizeMode);
        } catch (Exception ignored) { }
        return c;
    }
}
