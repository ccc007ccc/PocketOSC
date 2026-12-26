package io.pocketfbt;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.widget.TextView;

import java.util.Locale;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

import io.pocketfbt.pose.HmrSupport;
import io.pocketfbt.pose.PoseModels;

/** On-device checks. Camera use requires the explicit -e camera yes instrumentation argument. */
public final class DeviceChecks extends Instrumentation {
    private boolean camera, replay, stability, partial, foreground;
    private String review;
    private int stance = -1;
    private int stride = 1;
    private boolean headless;
    private final Bundle results = new Bundle();
    private MainActivity screen;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        camera = arguments != null && "yes".equals(arguments.getString("camera"));
        foreground = arguments != null && "yes".equals(arguments.getString("foreground"));
        replay = arguments != null && "yes".equals(arguments.getString("replay"));
        partial = arguments != null && "yes".equals(arguments.getString("partial"));
        stability = arguments != null && "yes".equals(arguments.getString("stability"));
        review = arguments == null ? null : arguments.getString("review");
        if (review != null) {
            stance = Integer.parseInt(arguments.getString("stance", "-1"));
            stride = Integer.parseInt(arguments.getString("stride", "1"));
        }
        headless = arguments != null && "yes".equals(arguments.getString("headless"));
        start();
    }

    @Override public void onStart() {
        int code = Activity.RESULT_OK;
        Activity preview = null;
        try {
            // Some phones suspend long-running instrumentation without a visible activity.
            // The setup screen alone needs neither camera access nor a tracking session.
            if (foreground && !camera) {
                preview = startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            if (review != null) {
                VideoReview.run(getTargetContext(), results, PoseModels.valueOf(review), stance, stride);
                results.putString("result", "PASS");
                return;
            }
            if (headless) VideoReview.headless(getTargetContext(), results);
            checkRotation();
            checkModels();
            if (replay) ReplayChecks.run(getTargetContext(), results);
            if (partial) ReplayChecks.partial(getTargetContext(), results);
            if (stability && HmrSupport.ENABLED) StabilityChecks.run(getTargetContext(), results);
            if (camera) checkCamera();
            results.putString("result", "PASS");
        } catch (Throwable failure) {
            results.putString("failure", Log.getStackTraceString(failure));
            code = Activity.RESULT_CANCELED;
        } finally {
            if (preview != null) runOnMainSync(preview::finish);
            finish(code, results);
        }
    }

    static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    void checkRotation() {
        for (int degrees : new int[]{0, 90, 180, 270}) {
            Bitmap image = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888);
            image.setPixel(0, 0, Color.GREEN);
            Bitmap result = FrameAnalyzer.rotate(image, degrees);
            int x = degrees == 0 || degrees == 270 ? 0 : result.getWidth()-1;
            int y = degrees == 0 || degrees == 90 ? 0 : result.getHeight()-1;
            require(result.getWidth() == (degrees % 180 == 0 ? 3 : 2) && result.getPixel(x, y) == Color.GREEN,
                    "Unmirrored rotation failed at " + degrees);
            var crop = new android.graphics.RectF(0, 0, 1, 1);
            FrameAnalyzer.rotateCrop(crop, 3, 2, degrees);
            require(crop.left == x && crop.top == y && crop.width() == 1 && crop.height() == 1,
                    "Rotation mismatch in preview crop at " + degrees);
            result.recycle();
        }
        results.putString("rotation", "PASS");
    }

    void checkModels() {
        for (var model : new PoseModels[]{PoseModels.FULL, PoseModels.LITE}) {
            try (var estimator = model.open(getTargetContext())) {
                for (int i = 0; i < 3; i++) {
                    Bitmap image = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888);
                    image.eraseColor(Color.BLACK);
                    var pose = estimator.estimate(image, 1_000_000L + i, 900);
                    require(pose.joints().isEmpty() && pose.width() == 720 && pose.height() == 1280
                            && pose.timestampNanos() == 1_000_000L + i, model + " blank frame");
                    if (!image.isRecycled()) image.recycle();
                }
            }
            results.putString(model.name(), "PASS");
        }
    }

    private static final String TEST_SETTINGS = "pocketfbt.instrumentation";

    @Override public void callActivityOnCreate(Activity activity, Bundle savedInstanceState) {
        if (activity instanceof MainActivity main) main.settingsName = TEST_SETTINGS;
        super.callActivityOnCreate(activity, savedInstanceState);
    }

    void checkCamera() throws Exception {
        Context context = getTargetContext();
        var config = context.getSharedPreferences(TEST_SETTINGS, Context.MODE_PRIVATE);
        var lenses = context.getSharedPreferences(TEST_SETTINGS + ".camera", Context.MODE_PRIVATE);
        try {
            config.edit().clear().putString("height", "175").commit();
            lenses.edit().clear().commit();
            Intent intent = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            screen = (MainActivity) startActivitySync(intent);
            waitForIdleSync();
            require(!enabled(R.id.start), "Tracking enabled before any image");
            click(R.id.open);
            waitUntil(() -> enabled(R.id.start), "First image");
            String first = label(R.id.lens);
            results.putString("first", first);
            measure(PoseModels.FULL);
            checkAlignment("first");
            results.putString("fullStats", label(R.id.stats));
            require(label(R.id.address).isEmpty(), "Camera check requires local-only mode");
            checkRemote();
            click(R.id.start);
            require(!enabled(R.id.address), "Missing session");
            runOnMainSync(() -> screen.selectModel(PoseModels.LITE));
            require(enabled(R.id.address), "Model switch did not stop session");
            waitUntil(() -> enabled(R.id.start), "Lite preview");
            measure(PoseModels.LITE);
            results.putString("liteStats", label(R.id.stats));
            if (HmrSupport.ENABLED) {
                runOnMainSync(() -> screen.selectModel(PoseModels.FIT1));
                waitUntil(() -> enabled(R.id.start), "Fit1 preview");
                measure(PoseModels.FIT1);
                results.putString("fitStats", label(R.id.stats));
                runOnMainSync(() -> screen.selectModel(PoseModels.FULL));
                waitUntil(() -> enabled(R.id.start), "Return to Full");
            }
            int[] main = {-1};
            runOnMainSync(() -> {
                main[0] = screen.lensLabels().indexOf("后置 1×");
                if (main[0] >= 0) screen.selectLens(main[0]);
            });
            waitUntil(() -> enabled(R.id.start), "Main preview");
            String manual = label(R.id.lens);
            if (main[0] >= 0) require(manual.equals("后置 1×"), "Main lens unavailable");
            results.putString("manual", manual);
            SystemClock.sleep(300);
            checkAlignment("manual");
            click(R.id.camera);
            require(!enabled(R.id.start), "Camera close did not stop tracking");
            click(R.id.open);
            waitUntil(() -> enabled(R.id.start), "Reopening camera");
            require(manual.equals(label(R.id.lens)), "Lens preference lost");
            click(R.id.camera);
            results.putString("restore", "PASS");
        } finally {
            if (screen != null) {
                runOnMainSync(() -> screen.finish());
                waitForIdleSync();
                SystemClock.sleep(450);
            }
            config.edit().clear().commit();
            lenses.edit().clear().commit();
        }
    }

    private void checkAlignment(String lens) {
        float[] corners = new float[6];
        int[] sizes = new int[4];
        runOnMainSync(() -> {
            PoseOverlay overlay = screen.findViewById(R.id.overlay);
            var matrix = overlay.previewTransform();
            if (matrix == null) return;
            sizes[0] = overlay.skeleton.width();
            sizes[1] = overlay.skeleton.height();
            sizes[2] = overlay.getWidth();
            sizes[3] = overlay.getHeight();
            corners[2] = corners[4] = sizes[0];
            corners[5] = sizes[1];
            matrix.mapPoints(corners);
        });
        int w = sizes[0], h = sizes[1];
        double width = Math.abs(corners[2]-corners[0]), height = corners[5]-corners[3];
        results.putString("alignment_" + lens, Arrays.toString(corners));
        require(width > 0 && height > 0 && Math.abs(corners[3]-corners[1]) < 2
                && Math.abs(corners[2]-corners[4]) < 2 && Math.abs(width*h/(height*w)-1) < 0.02,
                "Overlay rotated or stretched " + Arrays.toString(corners));
        require(Math.abs(corners[0]+corners[4]-sizes[2]) < 0.04*width
                && Math.abs(corners[1]+corners[5]-sizes[3]) < 0.04*height,
                "Overlay off centre " + Arrays.toString(corners));
    }

    private void measure(PoseModels model) {
        // Skip startup and collect the same time window for each live preview.
        SystemClock.sleep(500);
        var samples = new Samples(model);
        screen.measureFrames(samples);
        SystemClock.sleep(2400);
        screen.measureFrames(null);
        results.putString("camera_" + model, samples.report());
    }

    private static final class Samples implements FrameAnalyzer.TimingListener {
        final PoseModels model;
        final long[] total = new long[256], stage = new long[5];
        long first, last, delivery, prepare;
        int count, observed, delivered, decoded;

        Samples(PoseModels model) { this.model = model; }

        @Override public synchronized void sample(PoseModels source, long end, long age, long ready,
                                                   long elapsed, boolean found, long[] timings) {
            if (source != model || count == total.length) return;
            if (count == 0) first = end;
            last = end;
            total[count++] = elapsed;
            prepare += ready;
            if (age >= 0) { delivered++; delivery += age; }
            if (found) observed++;
            if (timings != null) {
                if (timings[3] > 0) decoded++;
                for (int i = 0; i < stage.length; i++) stage[i] += timings[i];
            }
        }

        synchronized String report() {
            require(count >= 2 && last > first, model + " preview stopped");
            Arrays.sort(total, 0, count);
            double n = 1e6 * count;
            String summary = String.format(Locale.ROOT,
                    "%.1f FPS observed=%d/%d analysis P50=%.1f P95=%.1fms avg prepare=%.1f delivery=%.1f",
                    (count-1)*1e9/(last-first), observed, count, total[(count-1)/2]/1e6,
                    total[(95*count-1)/100]/1e6, prepare/n, delivered == 0 ? -1 : delivery/(1e6*delivered));
            return model != PoseModels.FIT1 ? summary : summary + String.format(Locale.ROOT,
                    " decoded=%d avg/frame detector=%.1f crop=%.1f fit=%.1f body=%.1f", decoded,
                    stage[0]/n, stage[1]/n, stage[2]/n, stage[3]/n);
        }
    }

    private void checkRemote() throws Exception {
        var loopback = java.net.InetAddress.getByName("127.0.0.1");
        runOnMainSync(() -> screen.remote.open(loopback, 0));
        waitUntil(() -> label(R.id.remoteInfo).startsWith("http://"), "Controller bind");
        String info = label(R.id.remoteInfo);
        String host = info.split("\\s+")[0].substring(7);
        require(!info.contains("配对码"), "Unexpected code prompt");
        var full = command(host, "{\"action\":\"state\",\"full\":true}");
        require(full.getBoolean("ready") && full.has("models") && full.has("bones") && full.has("names"),
                "Full controller state missing: " + full);
        var delta = command(host, "{\"action\":\"state\"}");
        require(delta.getBoolean("ready") && !delta.has("models") && !delta.has("bones") && !delta.has("names"),
                "Compact controller state missing: " + delta);
        require(command(host, "{\"action\":\"points\",\"points\":6}").getInt("points") == 6,
                "Remote tracker selection");
        require(command(host, "{\"action\":\"start\",\"height\":175,\"port\":9000,\"address\":\"\"}")
                .getBoolean("active"), "Remote start");
        require(command(host, "{\"action\":\"smoothing\",\"index\":1}").getInt("smoothing") == 1,
                "Remote smoothing");
        require(command(host, "{\"action\":\"restart\"}").getBoolean("active"), "Remote restart");
        var reload = command(host, "{\"action\":\"state\",\"full\":true}");
        require(reload.getBoolean("active") && reload.getInt("points") == 6 && reload.has("models")
                && reload.has("bones") && reload.has("names"), "Controller reload lost state");
        require(!command(host, "{\"action\":\"stop\"}").getBoolean("active"), "Remote stop");
        runOnMainSync(() -> screen.remote.close());
        results.putString("controller", "PASS");
    }

    private static org.json.JSONObject command(String host, String body) throws Exception {
        try (var client = new java.net.Socket("127.0.0.1", Integer.parseInt(host.split(":")[1]))) {
            client.setSoTimeout(3000);
            var request = "POST /api HTTP/1.1\r\nHost: " + host + "\r\nOrigin: http://" + host
                    + "\r\nContent-Type: application/json"
                    + "\r\nContent-Length: " + body.length() + "\r\n\r\n" + body;
            client.getOutputStream().write(request.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var reader = new java.io.BufferedReader(new java.io.InputStreamReader(client.getInputStream(),
                    java.nio.charset.StandardCharsets.UTF_8));
            require(reader.readLine().startsWith("HTTP/1.1 200"), "Controller status");
            while (!reader.readLine().isEmpty()) { }
            return new org.json.JSONObject(reader.readLine());
        }
    }

    void click(int id) {
        runOnMainSync(() -> screen.findViewById(id).performClick());
    }

    boolean enabled(int id) {
        boolean[] value = {false};
        runOnMainSync(() -> value[0] = screen.findViewById(id).isEnabled());
        return value[0];
    }

    String label(int id) {
        String[] value = {""};
        runOnMainSync(() -> value[0] = screen.<TextView>findViewById(id).getText().toString());
        return value[0];
    }

    void waitUntil(BooleanSupplier test, String step) {
        long deadline = SystemClock.uptimeMillis() + 12500;
        while (!test.getAsBoolean()) {
            if (SystemClock.uptimeMillis() > deadline) throw new AssertionError(step + " timed out. " + label(R.id.status));
            SystemClock.sleep(60);
        }
    }
}
