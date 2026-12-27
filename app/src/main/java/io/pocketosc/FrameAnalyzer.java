package io.pocketosc;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.Log;

import androidx.camera.core.ImageProxy;

import java.util.function.Consumer;

import io.pocketosc.core.Observation;
import io.pocketosc.pose.PoseEstimator;
import io.pocketosc.pose.PoseModels;

/** Lives on CameraController's serial analysis thread. No live camera buffers leave this class. */
final class FrameAnalyzer implements AutoCloseable {
    /** Opt-in benchmark sink. Never receives images or coordinates. */
    interface TimingListener {
        void sample(PoseModels model, long end, long delivery, long prepare, long total,
                    boolean observed, long[] stages);
    }
    volatile TimingListener timings;

    record Source(long generation, PoseModels model) {}
    /** A frame dropped before inference has no pose or crop and an expired deadline. */
    record Frame(Source source, TrackingSession session, Observation pose, RectF crop,
                 TrackingSession.Result result, boolean approximate, int fps, int validFps,
                 int deliveryMs, int analysisMs, long deadline) {
        static Frame dropped(Source source, TrackingSession session, long deadline) {
            return new Frame(source, session, null, null, session == null ? null : session.expired(),
                    false, 0, 0, -1, 0, deadline);
        }
    }

    private final Context context;
    private Source opened;
    private PoseEstimator estimator;
    private long windowStart;
    private int count, fps, valid, validFps;
    private TrackingSession measuredSession;

    FrameAnalyzer(Context context) {
        this.context = context.getApplicationContext();
    }

    void analyze(ImageProxy image, double focal, Source source, TrackingSession session, long delivery,
                 Consumer<Frame> onResult, Consumer<String> onFailure) {
        if (source == null) return;
        long deadline = FrameWatchdog.deadline(System.nanoTime(), delivery);
        try {
            if (opened != source) {
                close();
                opened = source;
                estimator = source.model().open(context);
                windowStart = SystemClock.elapsedRealtimeNanos();
                count = fps = valid = validFps = 0;
            }
            if (estimator == null) return; // An initialization or inference failure needs explicit retry.
            // Delivery and cold starts both consume the same end-to-end budget.
            if (FrameWatchdog.expired(System.nanoTime(), deadline)) {
                onResult.accept(Frame.dropped(source, session, deadline));
                return;
            }
            if (measuredSession != session) {
                measuredSession = session;
                windowStart = SystemClock.elapsedRealtimeNanos();
                count = fps = valid = validFps = 0;
            }
            long start = SystemClock.elapsedRealtimeNanos();
            var info = image.getImageInfo();
            RectF crop = new RectF(image.getCropRect());
            rotateCrop(crop, image.getWidth(), image.getHeight(), info.getRotationDegrees());
            boolean approximate = !(focal > 0 && Double.isFinite(focal));
            if (approximate) focal = 1.05 * Math.hypot(image.getWidth(), image.getHeight());
            Bitmap upright = rotate(image.toBitmap(), info.getRotationDegrees());
            long prepared = SystemClock.elapsedRealtimeNanos();
            Observation pose;
            try {
                if (FrameWatchdog.expired(System.nanoTime(), deadline)) {
                    onResult.accept(Frame.dropped(source, session, deadline));
                    return;
                }
                pose = estimator.estimate(upright, info.getTimestamp(), focal);
            } finally {
                if (!upright.isRecycled()) upright.recycle();
            }
            var result = session == null ? null : session.process(pose, deadline);
            boolean expired = FrameWatchdog.expired(System.nanoTime(), deadline);
            if (!expired && result != null && result.completeLowerBody()) valid++;
            long end = SystemClock.elapsedRealtimeNanos();
            var listener = timings;
            if (listener != null) listener.sample(source.model(), end, delivery, prepared - start, end - start,
                    !pose.joints().isEmpty(), estimator instanceof PoseEstimator.Profiled m ? m.timingNanos() : null);
            count++;
            if (end - windowStart >= 1_000_000_000L) {
                fps = (int) Math.round(count * 1e9 / (end - windowStart));
                validFps = (int) Math.round(valid * 1e9 / (end - windowStart));
                valid = 0;
                windowStart = end;
                count = 0;
            }
            onResult.accept(new Frame(source, session, pose, crop, result, approximate, fps, validFps,
                    delivery < 0 ? -1 : (int) (delivery / 1_000_000L), (int) ((end - start) / 1_000_000L), deadline));
        } catch (RuntimeException | LinkageError error) {
            Log.e("PocketOSC", "Analysis failed for " + source.model(), error);
            close();
            opened = source;
            onFailure.accept(source.model() == PoseModels.FIT1
                    ? "Fit1 或 NPU 不可用，请切换到 MediaPipe Full 或 Lite。"
                    : "模型运行失败，请切换模型或重新打开相机");
        }
    }

    static void rotateCrop(RectF crop, int width, int height, int degrees) {
        if (degrees == 0) return;
        Matrix matrix = new Matrix();
        matrix.setRotate(degrees);
        matrix.postTranslate(degrees == 90 ? height : degrees == 180 ? width : 0,
                degrees == 270 ? width : degrees == 180 ? height : 0);
        matrix.mapRect(crop);
    }

    static Bitmap rotate(Bitmap original, int degrees) {
        if (degrees == 0) return original;
        Matrix matrix = new Matrix();
        matrix.setRotate(degrees);
        Bitmap rotated = Bitmap.createBitmap(original, 0, 0, original.getWidth(), original.getHeight(), matrix, false);
        if (rotated != original) original.recycle();
        return rotated;
    }

    @Override public void close() {
        // Native teardown can fail after releasing the lease. Detach first so a
        // retry or camera reopen never closes the same native estimator twice.
        PoseEstimator old = estimator;
        estimator = null;
        opened = null;
        measuredSession = null;
        if (old == null) return;
        try {
            old.close();
        } catch (RuntimeException | LinkageError error) {
            Log.w("PocketOSC", "Unable to close pose estimator", error);
        }
    }
}
