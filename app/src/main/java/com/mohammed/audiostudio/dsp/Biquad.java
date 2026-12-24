package com.mohammed.audiostudio.dsp;

/** RBJ biquads. Coefficients are {b0, b1, b2, a1, a2} normalised by a0. */
public final class Biquad {
    private Biquad() {}

    public static float[] run(float[] x, double[] k) {
        float[] y = new float[x.length];
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        for (int i = 0; i < x.length; i++) {
            double v = x[i];
            double o = k[0] * v + k[1] * x1 + k[2] * x2 - k[3] * y1 - k[4] * y2;
            x2 = x1; x1 = v; y2 = y1; y1 = o;
            y[i] = (float) o;
        }
        return y;
    }

    /** Stateful filter for streaming use. */
    public static final class State {
        private final double[] k;
        private double x1, x2, y1, y2;

        public State(double[] k) { this.k = k; }

        public float step(float in) {
            double v = in;
            double o = k[0] * v + k[1] * x1 + k[2] * x2 - k[3] * y1 - k[4] * y2;
            x2 = x1; x1 = v; y2 = y1; y1 = o;
            return (float) o;
        }
    }

    public static double[] highpass(int sr, double fc, double q) {
        double w0 = 2 * Math.PI * fc / sr, alpha = Math.sin(w0) / (2 * q), c = Math.cos(w0);
        double a0 = 1 + alpha;
        return new double[]{(1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0};
    }

    public static double[] lowpassK(int sr, double fc, double q) {
        double w0 = 2 * Math.PI * fc / sr, alpha = Math.sin(w0) / (2 * q), c = Math.cos(w0);
        double a0 = 1 + alpha;
        return new double[]{(1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0};
    }

    /**
     * Notch: cuts fc by depthDb with a -3 dB width of fc/q. Built as 1 − (1−g)·bandpass, so
     * outside the narrow band the sound passes completely untouched.
     */
    public static double[] notch(int sr, double fc, double q, double depthDb) {
        double w0 = 2 * Math.PI * fc / sr, alpha = Math.sin(w0) / (2 * q), c = Math.cos(w0);
        double a0 = 1 + alpha, k = 1 - Math.pow(10, -Math.abs(depthDb) / 20);
        // a = {1+α, −2c, 1−α}; bandpass b = {α, 0, −α}
        return new double[]{(1 + alpha - k * alpha) / a0, -2 * c / a0, (1 - alpha + k * alpha) / a0,
                -2 * c / a0, (1 - alpha) / a0};
    }

    public static double[] peaking(int sr, double fc, double q, double gainDb) {
        double a = Math.pow(10, gainDb / 40), w0 = 2 * Math.PI * fc / sr, alpha = Math.sin(w0) / (2 * q), c = Math.cos(w0);
        double a0 = 1 + alpha / a;
        return new double[]{(1 + alpha * a) / a0, -2 * c / a0, (1 - alpha * a) / a0, -2 * c / a0, (1 - alpha / a) / a0};
    }

    /** Low shelf: gainDb below fc. */
    public static double[] lowShelf(int sr, double fc, double gainDb) {
        double a = Math.pow(10, gainDb / 40), w0 = 2 * Math.PI * fc / sr, c = Math.cos(w0);
        double alpha = Math.sin(w0) / 2 * Math.sqrt(2);
        double sa = 2 * Math.sqrt(a) * alpha;
        double b0 = a * ((a + 1) - (a - 1) * c + sa);
        double b1 = 2 * a * ((a - 1) - (a + 1) * c);
        double b2 = a * ((a + 1) - (a - 1) * c - sa);
        double a0 = (a + 1) + (a - 1) * c + sa;
        double a1 = -2 * ((a - 1) + (a + 1) * c);
        double a2 = (a + 1) + (a - 1) * c - sa;
        return new double[]{b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
    }

    /** High shelf: gainDb above fc. */
    public static double[] highShelf(int sr, double fc, double gainDb) {
        double a = Math.pow(10, gainDb / 40), w0 = 2 * Math.PI * fc / sr, c = Math.cos(w0);
        double alpha = Math.sin(w0) / 2 * Math.sqrt(2);
        double sa = 2 * Math.sqrt(a) * alpha;
        double b0 = a * ((a + 1) + (a - 1) * c + sa);
        double b1 = -2 * a * ((a - 1) + (a + 1) * c);
        double b2 = a * ((a + 1) + (a - 1) * c - sa);
        double a0 = (a + 1) - (a - 1) * c + sa;
        double a1 = 2 * ((a - 1) - (a + 1) * c);
        double a2 = (a + 1) - (a - 1) * c - sa;
        return new double[]{b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
    }
}
