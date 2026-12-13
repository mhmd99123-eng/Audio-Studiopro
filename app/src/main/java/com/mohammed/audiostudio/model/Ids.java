package com.mohammed.audiostudio.model;

import java.util.concurrent.atomic.AtomicLong;

public final class Ids {
    private static final AtomicLong last = new AtomicLong();

    private Ids() {}

    /** Unique, time ordered, file-name safe id. */
    public static String next() {
        long now = System.currentTimeMillis();
        long v = last.updateAndGet(prev -> Math.max(prev + 1, now));
        return Long.toString(v, 36);
    }
}
