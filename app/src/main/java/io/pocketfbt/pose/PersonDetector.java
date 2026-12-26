package io.pocketfbt.pose;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.Log;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.Detection;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.core.Delegate;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetectorResult;

import java.nio.ByteBuffer;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import io.pocketfbt.BuildConfig;

/** Person boxes can be acquired when the head is outside the frame. */
final class PersonDetector implements AutoCloseable {
    record Region(double x, double y, double radius, double score) {}
    private final Context context;
    private final ByteBuffer weights;
    // Create, run and release the GPU delegate on the same thread.
    private ObjectDetector model;
    private boolean useGpu = BuildConfig.DETECTOR_GPU;
    private final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
    private Region previous;
    private long lastSeen;
    private long lastDetection;
    // One in-flight refresh. Only the analyzer thread changes tracking state.
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "PocketOSC-detect"));
    private Future<Region> refresh;
    private int lastWidth, lastHeight;
    private boolean reacquire;
    private long lastFrame;
    private static final long REFRESH_NS = 55_000_000L;
    private static final long FAST_REFRESH_NS = 28_000_000L;
    private static final long MAX_AGE_NS = 100_000_000L;

    PersonDetector(Context context, ByteBuffer weights) {
        this.context = context.getApplicationContext();
        this.weights = weights;
    }

    private ObjectDetector open(Delegate delegate) {
        var base = BaseOptions.builder().setModelAssetBuffer(weights.duplicate())
                .setDelegate(delegate).build();
        // The GPU calculator aborts with a single-class allowlist. Select people after detection.
        return ObjectDetector.createFromOptions(context, ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(base).setScoreThreshold(0.35f).build());
    }

    Region detect(Bitmap image, long time) {
        int w = image.getWidth(), h = image.getHeight();
        long interval = time - lastFrame;
        lastFrame = time;
        boolean reset = w != lastWidth || h != lastHeight || interval <= 0 || interval > MAX_AGE_NS;
        if (refresh != null) finishRefresh();
        long age = time - lastDetection;
        if (reset || reacquire) previous = null;
        // Keep up with movement at the frame edge and at high input rates.
        boolean edge = previous != null && Math.min(previous.x, w - previous.x) < 0.45 * previous.radius;
        long cadence = edge || interval < 25_000_000L ? FAST_REFRESH_NS : REFRESH_NS;
        if (!reset && !reacquire && age < cadence) return previous;
        lastWidth = w;
        lastHeight = h;
        lastDetection = time;
        Bitmap small = downsample(image);
        // The worker owns this copy, never a camera buffer. Overlap a refresh with Fit1
        // only while a recent crop is usable. Wait for the current image after hip loss.
        refresh = worker.submit(() -> locate(small, w, h));
        if (previous != null && time - lastSeen <= MAX_AGE_NS) {
            return previous;
        }
        reacquire = false;
        finishRefresh();
        return previous;
    }

    void reacquire() { reacquire = true; }

    private void finishRefresh() {
        try {
            Region raw = refresh.get();
            previous = raw == null ? null : stabilize(raw, lastDetection);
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
            var boxes = detectObjects(input).detections();
            Detection person = null;
            for (var candidate : boxes) {
                if (candidate.categories().isEmpty()) continue;
                var category = candidate.categories().get(0);
                if ("person".equals(category.categoryName())
                        && (person == null || category.score() > person.categories().get(0).score())) person = candidate;
            }
            if (person == null) return null;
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

    private ObjectDetectorResult detectObjects(MPImage input) {
        if (useGpu) {
            try {
                if (model == null) model = open(Delegate.GPU);
                return model.detect(input);
            } catch (RuntimeException | LinkageError unavailable) {
                Log.w("PocketOSC", "GPU person detector unavailable, using CPU", unavailable);
                useGpu = false;
                if (model != null) model.close();
                model = null;
            }
        }
        if (model == null) model = open(Delegate.CPU);
        return model.detect(input);
    }

    // Keep the sampled pixels fixed for minor detector noise. Follow a genuine change of
    // centre or scale quickly. Only successful detections can seed the next crop.
    private Region stabilize(Region raw, long time) {
        double dt = (time - lastSeen) * 1e-9;
        lastSeen = time;
        if (previous == null || dt <= 0 || dt > 0.25) return raw;
        double dx = raw.x - previous.x, dy = raw.y - previous.y, dr = raw.radius - previous.radius;
        double distance = Math.max(Math.hypot(dx, dy), Math.abs(dr)) / previous.radius;
        if (distance >= 0.20) return raw;
        double gain = 1 - Math.exp(-dt * (6 + 320 * distance));
        gain *= Math.max(0, 1 - 0.012 / Math.max(0.012, distance));
        return new Region(previous.x + gain * dx, previous.y + gain * dy,
                previous.radius + gain * dr, raw.score);
    }

    @Override public void close() {
        // Finish the last refresh and GPU teardown before the analyzer releases the file lease.
        var closed = worker.submit(() -> { if (model != null) model.close(); });
        worker.shutdown();
        boolean interrupted = false;
        try {
            while (true) {
                try { closed.get(); break; }
                catch (InterruptedException pending) { interrupted = true; }
            }
        } catch (ExecutionException error) {
            Log.w("PocketOSC", "Closing person detector", error.getCause());
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
