package io.pocketosc.pose;

import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import io.pocketosc.components.ComponentFiles;

/** QNN HTP only. Keep device transfers, post-processing and validation inside the measured path. */
final class GlrHtp implements GlrBackend {
    private static final int SIDE = 448, POINTS = 729;
    private final ByteBuffer input = direct(SIDE * SIDE * 3);
    private final FloatBuffer coords = direct(POINTS * 8).asFloatBuffer();
    private final FloatBuffer variances = direct(POINTS * 4).asFloatBuffer();
    private OrtSession session;
    private OnnxTensor image, landmarks, uncertainty;
    private Map<String, OnnxTensor> feeds, fetches;

    GlrHtp(ComponentFiles files) throws Exception {
        try {
            openHtp(files.map(PoseCatalogKt.GLR_MODEL, PoseCatalog.GLR), files.directory("qnn").getAbsolutePath());
        } catch (Exception | LinkageError failure) {
            close();
            throw failure;
        }
    }

    private static ByteBuffer direct(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    private void openHtp(ByteBuffer model, String directory) throws Exception {
        var env = OrtEnvironment.getEnvironment();
        env.setTelemetry(false);
        try (var options = new OrtSession.SessionOptions()) {
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            QnnHtp.configure(env, options, directory);
            session = env.createSession(new GlrGraph(model).build(), options);
        }
        image = OnnxTensor.createTensor(env, input, new long[]{1, SIDE, SIDE, 3}, OnnxJavaType.UINT8);
        landmarks = OnnxTensor.createTensor(env, coords, new long[]{1, POINTS, 2});
        uncertainty = OnnxTensor.createTensor(env, variances, new long[]{1, POINTS, 1});
        feeds = Collections.singletonMap("v0", image);
        fetches = new HashMap<>();
        fetches.put("v880", landmarks);
        fetches.put("v879", uncertainty);
    }

    @Override public void infer(byte[] rgb, float[] xy, float[] sigma) throws OrtException {
        input.clear();
        input.put(rgb).flip();
        try (var ignored = session.run(feeds, fetches)) {
            coords.rewind();
            coords.get(xy);
            variances.rewind();
            variances.get(sigma);
        }
        // GLR ops 565..576 undo the soft coordinate clamp and scale log variance to pixels².
        for (int i = 0; i < xy.length; i++) {
            float x = xy[i];
            if (Math.abs(x) > 1) x = Math.signum(x) / (2 - Math.min(Math.abs(x), 1.99999988f));
            xy[i] = (x + 1) * 223.5f;
        }
        for (int i = 0; i < sigma.length; i++) sigma[i] = (float) (224 * Math.exp(sigma[i] * .5));
    }

    @Override public void close() {
        feeds = fetches = null;
        if (image != null) image.close();
        if (landmarks != null) landmarks.close();
        if (uncertainty != null) uncertainty.close();
        image = landmarks = uncertainty = null;
        if (session != null) {
            try { session.close(); }
            catch (OrtException error) { Log.w("PocketOSC", "GLR HTP close failed", error); }
            session = null;
        }
    }
}
