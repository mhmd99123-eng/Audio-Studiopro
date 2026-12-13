package com.mohammed.audiostudio.dsp;

/** Progress callback for long jobs. Return false to cancel. */
public interface Progress {
    boolean update(float fraction);

    Progress NONE = f -> true;

    final class Cancelled extends RuntimeException {
        public Cancelled() { super("cancelled"); }
    }
}
