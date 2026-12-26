package io.pocketfbt.pose;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector;

import java.util.Collections;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Person boxes can be acquired when the head is outside the frame. */
final class PersonDetector implements AutoCloseable {
    record Region(double x, double y, double radius, double score) {}
    private final ObjectDetector model;
    private final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
    private Region previous;
    private long lastSeen;
    private long lastDetection;
    // One in-flight refresh. Only the analyzer thread changes tracking state.
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "PocketFBT-detect"));
    private Future<Region> refresh;
    private int lastWidth, lastHeight;
    private boolean reacquire;
    private long lastFrame;
    private static final long REFRESH_NS = 55_000_000L;
    private static final long MAX_AGE_NS = 100_000_000L;

    PersonDetector(Context context) {
        var base = BaseOptions.builder().setModelAssetPath("efficientdet_lite0.tflite").build();
        model = ObjectDetector.createFromOptions(context, ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(base).setCategoryAllowlist(Collections.singletonList("person"))
                .setMaxResults(1).setScoreThreshold(0.35f).build());
    }

    Region detect(Bitmap image, long time) {
        int w = image.getWidth(), h = image.getHeight();
        long interval = time - lastFrame;
        lastFrame = time;
        boolean reset = w != lastWidth || h != lastHeight || interval <= 0;
        if (refresh != null) {
            Region raw = finishRefresh();
            previous = raw == null ? null : stabilize(raw, lastDetection);
        }
        long age = time - lastDetection;
        if (reset) previous = null;
        // Near an edge a small movement can take the person out of the crop entirely.
        // Use a current-frame detection in that case and after losing either hip.
        boolean edge = previous != null && Math.min(previous.x, w - previous.x) < 0.45 * previous.radius;
        // At high capture rates keep the crop at most one frame behind. A deferred
        // refresh would be a second stale frame and tends to miss quick entrances.
        boolean highRate = interval < 25_000_000L;
        if (!reset && (highRate ? previous != null && age == interval
                : !reacquire && age < (edge ? 30_000_000L : REFRESH_NS))) return previous;
        lastWidth = w;
        lastHeight = h;
        lastDetection = time;
        Bitmap small = downsample(image);
        if (!highRate && !edge && !reacquire && previous != null && time - lastSeen <= MAX_AGE_NS) {
            // The worker owns this independent copy, never a camera buffer. Fit1 runs on
            // the current image with the last good box. Consume the result on the next frame.
            refresh = worker.submit(() -> locate(small, w, h));
            return previous;
        }
        reacquire = false;
        Region raw = locate(small, w, h);
        return previous = raw == null ? null : stabilize(raw, time);
    }

    void reacquire() { reacquire = true; }

    private Region finishRefresh() {
        try {
            return refresh.get();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during person detection", error);
        } catch (ExecutionException error) {
            throw new IllegalStateException("Person detection failed", error.getCause());
        } finally {
            refresh = null;
        }
    }

    private Bitmap downsample(Bitmap image) {
        // MPImage may recycle its bitmap. Keep the Fit1 input intact.
        int w = image.getWidth(), h = image.getHeight();
        float down = Math.min(1f, 512f / Math.max(w, h));
        int sw = Math.round(w*down), sh = Math.round(h*down);
        Bitmap small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        new Canvas(small).drawBitmap(image, null, new Rect(0, 0, sw, sh), filter);
        return small;
    }

    private Region locate(Bitmap small, int w, int h) {
        int sw = small.getWidth(), sh = small.getHeight();
        try (var input = new BitmapImageBuilder(small).build()) {
            var boxes = model.detect(input).detections();
            if (boxes.isEmpty()) return null;
            var person = boxes.get(0);
            var box = person.boundingBox();
            double width = box.width() * w / sw, height = box.height() * h / sh;
            double extra = box.top < sh * 0.035 ? 0.30 * height : 0;
            double size = Math.max(width, height + extra);
            if (size < Math.max(w,h) * 0.13) return null;
            return new Region(box.centerX() * w / sw, box.centerY() * h / sh - extra / 2,
                    size / (2 * 0.866), person.categories().get(0).score());
        } finally {
            if (!small.isRecycled()) small.recycle();
        }
    }

    // Keep the sampled pixels fixed for minor detector noise. Follow a genuine change of
    // centre or scale quickly. Only successful detections can seed the next crop.
    private Region stabilize(Region raw, long time) {
        double dt = (time - lastSeen) * 1e-9;
        lastSeen = time;
        if (previous == null || dt <= 0 || dt > 0.25) return previous = raw;
        double dx = raw.x - previous.x, dy = raw.y - previous.y, dr = raw.radius - previous.radius;
        double distance = Math.max(Math.hypot(dx, dy), Math.abs(dr)) / previous.radius;
        if (distance >= 0.20) return previous = raw;
        double gain = 1 - Math.exp(-dt * (6 + 320 * distance));
        gain *= Math.max(0, 1 - 0.012 / Math.max(0.012, distance));
        return previous = new Region(previous.x + gain * dx, previous.y + gain * dy,
                previous.radius + gain * dr, raw.score);
    }

    @Override public void close() {
        // Queue shutdown behind a possible last refresh. Do not close a model in use.
        if (refresh == null) model.close();
        else worker.execute(model::close);
        worker.shutdown();
    }
}
