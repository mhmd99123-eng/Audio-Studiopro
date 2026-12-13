package com.mohammed.audiostudio;

import android.app.Application;
import android.os.Build;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;

/** Saves crash reports so they can be copied and sent for fixing. */
public final class App extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter sw = new StringWriter();
                PrintWriter pw = new PrintWriter(sw);
                pw.println("AudioStudio " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")");
                pw.println(Build.MANUFACTURER + " " + Build.MODEL + " Android " + Build.VERSION.RELEASE);
                pw.println("Thread: " + t.getName());
                e.printStackTrace(pw);
                pw.flush();
                try (FileWriter fw = new FileWriter(crashFile(this))) { fw.write(sw.toString()); }
            } catch (Throwable ignored) { }
            if (previous != null) previous.uncaughtException(t, e);
        });
    }

    public static File crashFile(android.content.Context c) { return new File(c.getFilesDir(), "crash.txt"); }
}
