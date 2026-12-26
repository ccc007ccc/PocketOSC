package io.pocketfbt.pose;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtHardwareDevice;
import ai.onnxruntime.OrtSession;
import io.pocketfbt.BuildConfig;
import io.pocketfbt.core.Joint;
import io.pocketfbt.core.Landmark;
import io.pocketfbt.core.Observation;
import io.pocketfbt.core.Vec3;

/** Single-person Medium Fit1. HTP for the network, CPU for the body graph. */
public final class HmrSupport implements PoseEstimator.Profiled {
    public static final boolean ENABLED = true;
    private static final int SIDE = 288;
    private static final Joint[] JOINTS = Joint.values();
    private static final String PROVIDER = "QNNExecutionProvider";
    private static boolean registered;
    private final Bitmap crop = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
    private final Canvas canvas = new Canvas(crop);
    private final Matrix transform = new Matrix();
    private final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final int[] pixels = new int[SIDE*SIDE];
    private final byte[] rgb = new byte[SIDE*SIDE*3];
    private final ByteBuffer image = ByteBuffer.allocateDirect(rgb.length).order(ByteOrder.nativeOrder());
    private final Map<String, OnnxTensor> feeds = new HashMap<>();
    private final float[] uv = new float[140], xyz = new float[210], translation = new float[3];
    private final FloatBuffer cliff = floats(3), square = floats(4), camera = floats(3);
    private PersonDetector detector;
    private OrtSession fit, body;
    private ByteBuffer networkBytes, bodyBytes;
    private final long[] lastStageNanos = new long[5];

    private HmrSupport() {}

    public static PoseEstimator open(Context context, boolean npu) {
        var result = new HmrSupport();
        try {
            result.initialize(context.getApplicationContext(), npu);
            return result;
        } catch (Exception | LinkageError failure) {
            result.close();
            throw new IllegalStateException("Cannot initialize InstantHMR", failure);
        }
    }

    private static FloatBuffer floats(int n) {
        return ByteBuffer.allocateDirect(4*n).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private static ByteBuffer map(Context context, String name) throws IOException {
        try (var file = context.getAssets().openFd(name);
             var stream = new FileInputStream(file.getFileDescriptor())) {
            return stream.getChannel().map(FileChannel.MapMode.READ_ONLY, file.getStartOffset(), file.getLength());
        }
    }

    private static synchronized void configure(OrtEnvironment env, OrtSession.SessionOptions options,
                                               String directory) throws Exception {
        if (!registered) {
            Os.setenv("ADSP_LIBRARY_PATH", directory + ";/vendor/lib/rfsa/adsp;/vendor/dsp", true);
            env.registerExecutionProviderLibrary(PROVIDER, new File(directory, "libonnxruntime_providers_qnn.so").getPath());
            registered = true;
        }
        for (var ep : env.getEpDevices()) {
            if (!PROVIDER.equals(ep.getEpName()) || ep.getDevice().getType() != OrtHardwareDevice.OrtHardwareDeviceType.NPU) continue;
            options.addConfigEntry("session.disable_cpu_ep_fallback", "1");
            Map<String, String> settings = new HashMap<>();
            settings.put("backend_path", new File(directory, "libQnnHtp.so").getPath());
            settings.put("htp_performance_mode", "burst");
            options.addExecutionProvider(Collections.singletonList(ep), settings);
            return;
        }
        throw new IllegalStateException("QNN NPU unavailable");
    }

    private void initialize(Context context, boolean npu) throws Exception {
        var env = OrtEnvironment.getEnvironment();
        env.setTelemetry(false);
        detector = new PersonDetector(context);
        networkBytes = map(context, "instanthmr-medium-fit1.onnx");
        bodyBytes = map(context, "mhr-body.onnx");
        try (var options = new OrtSession.SessionOptions()) {
            if (npu) configure(env, options, context.getApplicationInfo().nativeLibraryDir);
            fit = env.createSession(networkBytes, options);
        }
        try (var options = new OrtSession.SessionOptions()) {
            options.setSymbolicDimensionValue("batch", 1);
            options.setIntraOpNumThreads(BuildConfig.BODY_THREADS);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            body = env.createSession(bodyBytes, options);
        }
        feeds.put("image", OnnxTensor.createTensor(env, image, new long[]{1, SIDE, SIDE, 3}, OnnxJavaType.UINT8));
        feeds.put("cliff_cond", OnnxTensor.createTensor(env, cliff, new long[]{1, 3}));
        feeds.put("crop_box", OnnxTensor.createTensor(env, square, new long[]{1, 4}));
        feeds.put("cam", OnnxTensor.createTensor(env, camera, new long[]{1, 3}));
    }

    private boolean prepare(Bitmap input, PersonDetector.Region region, double focal) {
        double cx = region.x(), cy = region.y();
        // Radius includes compensation for a tight detection and clipping at the top.
        double size = 2 * region.radius() * 0.9;
        double half = 0.6 * size;
        int x0 = (int) Math.floor(cx-half), y0 = (int) Math.floor(cy-half);
        int w = (int) Math.ceil(cx+half) - x0, h = (int) Math.ceil(cy+half) - y0;
        transform.setTranslate(-x0, -y0);
        transform.postScale((float) SIDE/w, (float) SIDE/h);
        canvas.drawColor(Color.BLACK);
        canvas.drawBitmap(input, transform, filter);
        crop.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE);
        // Ignore black padding around the actual image when checking a cached crop.
        if (!hasDetail(input, x0, y0, w, h)) return false;
        int i = 0;
        for (int pixel : pixels) {
            rgb[i++] = (byte) (pixel >> 16);
            rgb[i++] = (byte) (pixel >> 8);
            rgb[i++] = (byte) pixel;
        }
        image.rewind();
        image.put(rgb).rewind();
        float x = input.getWidth()*0.5f, y = input.getHeight()*0.5f;
        camera.put(0, (float) focal).put(1, x).put(2, y);
        square.put(0, x0).put(1, y0).put(2, w).put(3, h);
        cliff.put(0, (float) Math.atan((cx-x)/focal)).put(1, (float) Math.atan((cy-y)/focal))
                .put(2, (float) (size/focal));
        return true;
    }

    private boolean hasDetail(Bitmap input, int x0, int y0, int width, int height) {
        int left = Math.max(0, -x0 * SIDE / width) + 1;
        int top = Math.max(0, -y0 * SIDE / height) + 1;
        int right = Math.min(SIDE, (input.getWidth() - x0) * SIDE / width) - 1;
        int bottom = Math.min(SIDE, (input.getHeight() - y0) * SIDE / height) - 1;
        if (left >= right || top >= bottom) return false;
        int first = pixels[top * SIDE + left];
        for (int y = top; y < bottom; y += 5) {
            for (int x = left; x < right; x += 5) {
                if (pixels[y * SIDE + x] != first) return true;
            }
        }
        return false;
    }

    @Override public Observation estimate(Bitmap input, long time, double focal) {
        java.util.Arrays.fill(lastStageNanos, 0);
        long stage = System.nanoTime();
        int width = input.getWidth(), height = input.getHeight();
        var marks = new EnumMap<Joint, Landmark>(Joint.class);
        var region = detector.detect(input, time);
        lastStageNanos[0] = System.nanoTime() - stage;
        if (region != null && focal > 0 && Double.isFinite(focal)) {
            stage = System.nanoTime();
            if (!prepare(input, region, focal)) {
                detector.reacquire();
                return new Observation(time, width, height, focal, marks);
            }
            lastStageNanos[1] = System.nanoTime() - stage;
            stage = System.nanoTime();
            try (var fitOutput = fit.run(feeds)) {
                lastStageNanos[2] = System.nanoTime() - stage;
                read(fitOutput, "cam_trans", translation);
                read(fitOutput, "joints_2d", uv);
                var params = new HashMap<String, OnnxTensor>();
                for (String key : new String[]{"mhr_params", "shape_params"}) {
                    params.put(key, (OnnxTensor) fitOutput.get(key).get());
                }
                stage = System.nanoTime();
                try (var decoded = body.run(params, Collections.singleton("joints_3d"))) {
                    read(decoded, "joints_3d", xyz);
                }
                lastStageNanos[3] = System.nanoTime() - stage;
                stage = System.nanoTime();
                if (translation[2] > 0) {
                    for (Joint joint : JOINTS) {
                        Landmark point = landmark(joint, region.score(), width, height, focal);
                        if (point != null) marks.put(joint, point);
                    }
                }
                // Never keep propagating a stale box when the hips leave the crop.
                Landmark left = marks.get(Joint.LEFT_HIP), right = marks.get(Joint.RIGHT_HIP);
                if (left == null || right == null || !left.visible() || !right.visible()) detector.reacquire();
                lastStageNanos[4] = System.nanoTime() - stage;
            } catch (OrtException error) {
                throw new IllegalStateException("InstantHMR inference failed", error);
            }
        }
        return new Observation(time, width, height, focal, marks);
    }

    @Override public long[] timingNanos() { return lastStageNanos.clone(); }

    private static void read(OrtSession.Result outputs, String key, float[] dst) {
        var values = ((OnnxTensor) outputs.get(key).get()).getFloatBuffer();
        if (values.remaining() != dst.length) throw new IllegalStateException("Unexpected shape for " + key);
        values.get(dst);
    }

    private Vec3 point(int i) { return new Vec3(xyz[i*3], xyz[i*3+1], xyz[i*3+2]); }

    private Landmark landmark(Joint joint, double score, int w, int h, double f) {
        int i = switch (joint) {
            case NOSE -> 0;
            case LEFT_SHOULDER -> 5;
            case RIGHT_SHOULDER -> 6;
            case LEFT_ELBOW -> 7;
            case RIGHT_ELBOW -> 8;
            case LEFT_WRIST -> 62;
            case RIGHT_WRIST -> 41;
            case LEFT_HIP -> 9;
            case RIGHT_HIP -> 10;
            case LEFT_KNEE -> 11;
            case RIGHT_KNEE -> 12;
            case LEFT_ANKLE -> 13;
            case RIGHT_ANKLE -> 14;
            case LEFT_TOE -> 15;
            case LEFT_HEEL -> 17;
            case RIGHT_TOE -> 18;
            case RIGHT_HEEL -> 20;
        };
        int j = (joint == Joint.LEFT_TOE || joint == Joint.RIGHT_TOE) ? i+1 : i;
        double u = (uv[2*i]+uv[2*j])*0.5, v = (uv[2*i+1]+uv[2*j+1])*0.5;
        Vec3 p = point(i).add(point(j)).scale(0.5);
        Vec3 cam = p.add(new Vec3(translation[0], translation[1], translation[2]));
        if (!(cam.z() > 0.05 && cam.finite() && Double.isFinite(u) && Double.isFinite(v))) return null;
        // Public Fit1 provides no visibility per joint. Treat reprojection error as a quality gate.
        double residual = Math.hypot(u-w*0.5-f*cam.x()/cam.z(), v-h*0.5-f*cam.y()/cam.z());
        if (residual > 0.10 * Math.max(w, h)) return null;
        Vec3 relative = p.subtract(point(9).add(point(10)).scale(0.5));
        return new Landmark(u/w, v/h, relative, score);
    }

    @Override public void close() {
        for (var tensor : feeds.values()) tensor.close();
        feeds.clear();
        if (detector != null) detector.close();
        release(body);
        release(fit);
        body = fit = null;
        detector = null;
        bodyBytes = networkBytes = null;
        if (!crop.isRecycled()) crop.recycle();
    }

    private static void release(OrtSession session) {
        if (session == null) return;
        try { session.close(); } catch (OrtException error) { Log.w("PocketFBT", "Closing ONNX session", error); }
    }
}
