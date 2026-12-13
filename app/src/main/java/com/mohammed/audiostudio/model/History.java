package com.mohammed.audiostudio.model;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayDeque;
import java.util.Deque;

/** Undo/redo by snapshots of the track list. */
public final class History {
    private static final int MAX = 60;
    private final Deque<String> undo = new ArrayDeque<>();
    private final Deque<String> redo = new ArrayDeque<>();

    /** Call before changing the project. */
    public void save(Project p) {
        try {
            undo.push(p.editState().toString());
            while (undo.size() > MAX) undo.removeLast();
            redo.clear();
        } catch (JSONException ignored) { }
    }

    /** Push a state captured earlier (for live edits like the mixer). */
    public void pushState(String editStateJson) {
        undo.push(editStateJson);
        while (undo.size() > MAX) undo.removeLast();
        redo.clear();
    }

    public boolean canUndo() { return !undo.isEmpty(); }

    public boolean canRedo() { return !redo.isEmpty(); }

    public boolean undo(Project p) { return swap(p, undo, redo); }

    public boolean redo(Project p) { return swap(p, redo, undo); }

    private static boolean swap(Project p, Deque<String> from, Deque<String> to) {
        if (from.isEmpty()) return false;
        try {
            to.push(p.editState().toString());
            p.setEditState(new org.json.JSONObject(from.pop()));
            return true;
        } catch (JSONException e) {
            return false;
        }
    }

    /** Sources referenced anywhere in the history, so they are not deleted while undo is possible. */
    public java.util.Set<String> referencedSources() {
        java.util.Set<String> s = new java.util.HashSet<>();
        for (Deque<String> d : java.util.Arrays.asList(undo, redo)) {
            for (String json : d) {
                try {
                    Project tmp = new Project();
                    tmp.setEditState(new org.json.JSONObject(json));
                    s.addAll(tmp.usedSources());
                } catch (JSONException ignored) { }
            }
        }
        return s;
    }
}
