package com.mohammed.audiostudio;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.ext.SdkExtensions;
import android.provider.MediaStore;

import com.mohammed.audiostudio.audio.AudioEngine;
import com.mohammed.audiostudio.audio.Importer;
import com.mohammed.audiostudio.audio.ProjectStore;
import com.mohammed.audiostudio.audio.Sources;
import com.mohammed.audiostudio.audio.VideoIO;
import com.mohammed.audiostudio.dsp.Progress;
import com.mohammed.audiostudio.model.Clip;
import com.mohammed.audiostudio.model.Edits;
import com.mohammed.audiostudio.model.Ids;
import com.mohammed.audiostudio.model.Project;
import com.mohammed.audiostudio.model.Track;
import com.mohammed.audiostudio.ui.Dialogs;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * "Edit audio or video": turns files from the gallery, the file manager or the share menu into a
 * new project. A video keeps its picture inside the project so it can be saved back to the
 * gallery with the new sound.
 */
final class MediaOpen {
    static final int REQ_GALLERY = 41, REQ_FILES = 42;

    private MediaOpen() {}

    /** The system photo picker (videos only), or the gallery chooser on phones without it. */
    static void pickFromGallery(Activity a) {
        Intent i;
        if (photoPickerAvailable()) {
            i = new Intent(MediaStore.ACTION_PICK_IMAGES);
            i.setType("video/*");
        } else {
            i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("video/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
        }
        try {
            a.startActivityForResult(i, REQ_GALLERY);
        } catch (RuntimeException e) {
            Dialogs.message(a, "الاستديو", "ما قدرت أفتح الاستديو. جرّب «من الملفات».");
        }
    }

    static void pickFromFiles(Activity a) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            a.startActivityForResult(i, REQ_FILES);
        } catch (RuntimeException e) {
            Dialogs.message(a, "الملفات", "ما لقيت تطبيق لاختيار الملفات.");
        }
    }

    private static boolean photoPickerAvailable() {
        if (Build.VERSION.SDK_INT >= 33) return true;
        return Build.VERSION.SDK_INT >= 30 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 2;
    }

    /** Files returned by a picker. */
    static List<Uri> urisFromResult(Intent data) {
        List<Uri> uris = new ArrayList<>();
        if (data == null) return uris;
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) uris.add(data.getData());
        return uris;
    }

    /** Files sent to the app from the share menu or "open with". */
    @SuppressWarnings("deprecation")
    static List<Uri> urisFromShare(Intent in) {
        List<Uri> uris = new ArrayList<>();
        if (in == null || in.getAction() == null) return uris;
        switch (in.getAction()) {
            case Intent.ACTION_SEND: {
                Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
                if (u != null) uris.add(u);
                else if (in.getClipData() != null && in.getClipData().getItemCount() > 0) uris.add(in.getClipData().getItemAt(0).getUri());
                break;
            }
            case Intent.ACTION_SEND_MULTIPLE: {
                ArrayList<Uri> list = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (list != null) for (Uri u : list) if (u != null) uris.add(u);
                break;
            }
            case Intent.ACTION_VIEW:
                if (in.getData() != null) uris.add(in.getData());
                break;
            default:
        }
        return uris;
    }

    /** Make a project from the files (one after another on one track) and hand its id to onOpen. */
    static void createProject(Activity a, ProjectStore store, List<Uri> uris, Consumer<String> onOpen) {
        if (uris.isEmpty()) return;
        Session live = Session.current();
        if (live != null && live.engine.state() == AudioEngine.State.RECORDING) {
            Dialogs.message(a, "فيه تسجيل شغال", "وقّف التسجيل في «" + live.project.name + "» أول، وبعدها افتح الملف.");
            return;
        }
        AtomicBoolean cancelled = new AtomicBoolean();
        Dialogs.ProgressCard card = Dialogs.progress(a, "أجهّز الملف…", () -> cancelled.set(true));
        new Thread(() -> {
            String name = Importer.displayName(a, uris.get(0));
            Project p = Project.create(name);
            Track t = p.tracks.get(0);
            t.name = name;
            Sources sources = new Sources(store.sourcesDir(p.id));
            String err = null, note = null;
            boolean anything = false;
            try {
                // One video alone becomes a video project.
                boolean video = uris.size() == 1 && VideoIO.hasVideo(a, uris.get(0));
                int steps = uris.size() + (video ? 1 : 0);
                if (video) {
                    File pic = store.videoFile(p.id);
                    //noinspection ResultOfMethodCallIgnored
                    pic.getParentFile().mkdirs();
                    try {
                        long us = VideoIO.copyPicture(a, uris.get(0), pic, f -> {
                            card.update(f / steps);
                            return !cancelled.get();
                        });
                        p.videoLength = us * Project.SAMPLE_RATE / 1_000_000L;
                        p.videoName = name;
                        anything = p.videoLength > 0;
                    } catch (Progress.Cancelled e) {
                        throw e;
                    } catch (Exception e) {
                        note = "بعدّل الصوت بس: " + e.getMessage() + ". تقدر تصدّره صوت.";
                    }
                }
                long pos = 0;
                for (int i = 0; i < uris.size(); i++) {
                    final int k = i + (video ? 1 : 0);
                    String id;
                    try {
                        id = Importer.importUri(a, uris.get(i), sources, f -> {
                            card.update((k + f) / steps);
                            return !cancelled.get();
                        });
                    } catch (Progress.Cancelled e) {
                        throw e;
                    } catch (Exception e) {
                        if (video && p.isVideo()) { note = "الفيديو ما فيه صوت، أضف صوت من «استيراد» أو سجّل عليه."; continue; }
                        throw e;
                    }
                    Clip c = new Clip();
                    c.id = Ids.next();
                    c.src = id;
                    c.srcStart = 0;
                    c.length = sources.length(id);
                    c.start = pos;
                    c.fadeIn = Edits.EDGE_FADE;
                    c.fadeOut = Edits.EDGE_FADE;
                    c.clampFades();
                    if (c.length <= 0) continue;
                    Edits.insertOverwrite(t, c);
                    pos = c.end();
                    anything = true;
                }
                if (!anything) throw new java.io.IOException("ما لقيت صوت في الملف");
                store.save(p);
            } catch (Progress.Cancelled e) {
                err = "";
            } catch (Throwable e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            } finally {
                sources.shutdown();
            }
            if (err != null) store.delete(p.id);
            final String fe = err, fn = note;
            a.runOnUiThread(() -> {
                card.dismiss();
                if (fe != null) {
                    if (!fe.isEmpty()) Dialogs.message(a, "ما قدرت أفتح الملف", fe);
                    return;
                }
                if (fn != null) Dialogs.toast(a, fn);
                onOpen.accept(p.id);
            });
        }, "open-media").start();
    }
}
