package io.pocketfbt;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.widget.TextView;

import java.util.Map;
import java.util.function.BooleanSupplier;

import io.pocketfbt.pose.HmrSupport;
import io.pocketfbt.pose.PoseModels;

/** On-device checks. Camera use requires the explicit -e camera yes instrumentation argument. */
public final class DeviceChecks extends Instrumentation {
    private boolean camera, replay;
    private final Bundle results = new Bundle();
    private MainActivity screen;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        camera = arguments != null && "yes".equals(arguments.getString("camera"));
        replay = arguments != null && "yes".equals(arguments.getString("replay"));
        start();
    }

    @Override public void onStart() {
        int code = Activity.RESULT_OK;
        try {
            checkRotation();
            checkModels();
            if (replay) ReplayChecks.run(getTargetContext(), results);
            if (camera) checkCamera();
            results.putString("result", "PASS");
        } catch (Throwable failure) {
            results.putString("failure", Log.getStackTraceString(failure));
            code = Activity.RESULT_CANCELED;
        } finally {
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

    void checkCamera() {
        Context context = getTargetContext();
        var config = context.getSharedPreferences("pocketfbt", Context.MODE_PRIVATE);
        var lenses = context.getSharedPreferences("pocketfbt.camera", Context.MODE_PRIVATE);
        var settings = config.getAll();
        var selection = lenses.getAll();
        try {
            config.edit().putString("height", "175").putString("address", "").putString("model", "FULL").commit();
            lenses.edit().remove("lens").commit();
            Intent intent = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            screen = (MainActivity) startActivitySync(intent);
            waitForIdleSync();
            require(!enabled(R.id.start), "Tracking enabled before any image");
            click(R.id.open);
            waitUntil(() -> enabled(R.id.start), "First image");
            String first = label(R.id.lens);
            results.putString("first", first);
            SystemClock.sleep(1600);
            results.putString("fullStats", label(R.id.stats));
            require(label(R.id.address).isEmpty(), "Camera check requires local-only mode");
            click(R.id.start);
            require(!enabled(R.id.address), "Missing session");
            runOnMainSync(() -> screen.selectModel(PoseModels.LITE));
            require(enabled(R.id.address), "Model switch did not stop session");
            waitUntil(() -> enabled(R.id.start), "Lite preview");
            SystemClock.sleep(1300);
            results.putString("liteStats", label(R.id.stats));
            if (HmrSupport.ENABLED) {
                runOnMainSync(() -> screen.selectModel(PoseModels.FIT1));
                waitUntil(() -> enabled(R.id.start), "Fit1 preview");
                SystemClock.sleep(1500);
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
            restore(config, settings, "model", "address", "height", "port");
            restore(lenses, selection, "lens");
        }
    }

    static void restore(SharedPreferences prefs, Map<String, ?> values, String... keys) {
        var editor = prefs.edit();
        for (String key : keys) editor.putString(key, (String) values.get(key));
        editor.commit();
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
