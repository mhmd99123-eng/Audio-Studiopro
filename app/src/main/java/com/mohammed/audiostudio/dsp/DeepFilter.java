package com.mohammed.audiostudio.dsp;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * AI noise removal with DeepFilterNet3 (streaming ONNX export from the torchDF project,
 * 48 kHz, 512-sample hop). Each call of the model takes one hop of audio plus the recurrent
 * state and returns one enhanced hop. The model looks two hops ahead and overlaps one, so its
 * output comes three hops (1536 samples) after the input; the untouched signal is delayed by the
 * same amount before the two are mixed, otherwise anything below full strength sounds hollow.
 */
public final class DeepFilter extends BlockFx implements AutoCloseable {
    public static final int SAMPLE_RATE = 48000;
    private static final int HOP = 512;
    private static final int DELAY_HOPS = 3; // two of look-ahead, one of overlap

    private static final String[] STATE_NAMES = {
            "erb_norm_state", "band_unit_norm_state", "analysis_mem", "synthesis_mem",
            "rolling_erb_buf", "rolling_feat_spec_buf", "rolling_c0_buf",
            "rolling_spec_buf_x", "rolling_spec_buf_y", "enc_hidden", "erb_dec_hidden", "df_dec_hidden"};
    private static final long[][] STATE_SHAPES = {
            {32}, {1, 96, 1}, {512}, {512},
            {1, 1, 3, 32}, {1, 2, 3, 96}, {1, 64, 5, 96},
            {5, 513, 2}, {7, 513, 2}, {1, 1, 256}, {2, 1, 256}, {2, 1, 256}};

    private final OrtEnvironment env;
    private final OrtSession session;
    private final float[][] states = new float[STATE_NAMES.length][];
    private final float[][] past = new float[DELAY_HOPS][HOP];
    private int oldest;
    private final float strength;

    /**
     * @param model    bytes of the ONNX model
     * @param strength 0..1 mix of the cleaned signal (1 = fully cleaned)
     */
    public DeepFilter(byte[] model, float strength, int threads) throws OrtException {
        super(HOP);
        this.strength = Math.max(0f, Math.min(1f, strength));
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
        opts.setIntraOpNumThreads(Math.max(1, threads));
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        session = env.createSession(model, opts);
        for (int i = 0; i < STATE_NAMES.length; i++) {
            int size = 1;
            for (long d : STATE_SHAPES[i]) size *= (int) d;
            states[i] = new float[size];
        }
        // Initial normalisation states, as in torchDF.
        for (int i = 0; i < 32; i++) states[0][i] = -60f + (-90f + 60f) * i / 31f;
        for (int i = 0; i < 96; i++) states[1][i] = 0.001f + (0.0001f - 0.001f) * i / 95f;
    }

    @Override
    protected int algorithmicLatency() { return DELAY_HOPS * HOP; }

    @Override
    protected void processBlock(float[] in, float[] out) {
        Map<String, OnnxTensor> feed = new HashMap<>();
        OrtSession.Result result = null;
        try {
            feed.put("input_frame", OnnxTensor.createTensor(env, FloatBuffer.wrap(in.clone()), new long[]{HOP}));
            for (int i = 0; i < STATE_NAMES.length; i++) {
                feed.put(STATE_NAMES[i], OnnxTensor.createTensor(env, FloatBuffer.wrap(states[i]), STATE_SHAPES[i]));
            }
            result = session.run(feed);
            FloatBuffer enhanced = ((OnnxTensor) result.get(0)).getFloatBuffer();
            float[] wet = new float[HOP];
            enhanced.get(wet);
            for (int i = 0; i < STATE_NAMES.length; i++) {
                Optional<OnnxValue> v = result.get("new_" + STATE_NAMES[i]);
                if (v.isPresent()) {
                    FloatBuffer fb = ((OnnxTensor) v.get()).getFloatBuffer();
                    float[] next = new float[states[i].length];
                    fb.get(next);
                    states[i] = next;
                }
            }
            float[] dry = past[oldest];
            for (int i = 0; i < HOP; i++) {
                float w = Float.isNaN(wet[i]) ? 0f : wet[i];
                out[i] = strength * w + (1f - strength) * dry[i];
            }
        } catch (OrtException e) {
            throw new RuntimeException(e);
        } finally {
            for (OnnxTensor t : feed.values()) t.close();
            if (result != null) result.close();
        }
        System.arraycopy(in, 0, past[oldest], 0, HOP);
        oldest = (oldest + 1) % DELAY_HOPS;
    }

    @Override
    public void close() {
        try { session.close(); } catch (Exception ignored) { }
    }
}
