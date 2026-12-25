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

/** Person boxes can be acquired when the head is outside the frame. */
final class PersonDetector implements AutoCloseable {
    record Region(double x, double y, double radius, double score) {}
    private final ObjectDetector model;
    private final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
    private Region previous;
    private long lastSeen;
    private long lastDetection;
    private boolean reuseOnce;

    PersonDetector(Context context) {
        var base = BaseOptions.builder().setModelAssetPath("efficientdet_lite0.tflite").build();
        model = ObjectDetector.createFromOptions(context, ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(base).setCategoryAllowlist(Collections.singletonList("person"))
                .setMaxResults(1).setScoreThreshold(0.35f).build());
    }

    Region detect(Bitmap image, long time) {
        // The fitted crop leaves room for small motion between detector passes. Run the
        // expensive full-frame detector at 15 Hz while keeping Fit1 at camera rate.
        if (previous != null && !reuseOnce && time > lastDetection
                && time - lastDetection <= 100_000_000L) {
            reuseOnce = true;
            return previous;
        }
        reuseOnce = false;
        lastDetection = time;
        // MPImage may recycle its bitmap. Keep the Fit1 input intact.
        int w = image.getWidth(), h = image.getHeight();
        float down = Math.min(1f, 512f / Math.max(w, h));
        int sw = Math.round(w*down), sh = Math.round(h*down);
        Bitmap small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        new Canvas(small).drawBitmap(image, null, new Rect(0, 0, sw, sh), filter);
        try (var input = new BitmapImageBuilder(small).build()) {
            var boxes = model.detect(input).detections();
            if (boxes.isEmpty()) {
                previous = null;
                return null;
            }
            var person = boxes.get(0);
            var box = person.boundingBox();
            double width = box.width() * w / sw, height = box.height() * h / sh;
            double extra = box.top < sh * 0.035 ? 0.30 * height : 0;
            double size = Math.max(width, height + extra);
            if (size < Math.max(w,h) * 0.13) {
                previous = null;
                return null;
            }
            return stabilize(new Region(box.centerX() * w / sw, box.centerY() * h / sh - extra / 2,
                    size / (2 * 0.866), person.categories().get(0).score()), time);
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

    @Override public void close() { model.close(); }
}
