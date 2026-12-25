package io.pocketfbt;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.OptIn;
import androidx.camera.core.ImageProxy;
import androidx.camera.view.TransformExperimental;
import androidx.camera.view.transform.ImageProxyTransformFactory;
import androidx.camera.view.transform.OutputTransform;

import java.util.function.Consumer;

import io.pocketfbt.core.Observation;
import io.pocketfbt.pose.PoseEstimator;
import io.pocketfbt.pose.PoseModels;

/** Lives on CameraController's serial analysis thread. No live camera buffers leave this class. */
@OptIn(markerClass = TransformExperimental.class)
final class FrameAnalyzer implements AutoCloseable {
    record Source(long generation, PoseModels model) {}
    record Frame(Source source, TrackingSession session, Observation pose, OutputTransform transform,
                 TrackingSession.Result result, boolean approximate, int fps, int analysisMs) {}

    private final Context context;
    private final ImageProxyTransformFactory transforms = new ImageProxyTransformFactory();
    private Source opened;
    private PoseEstimator estimator;
    private long windowStart;
    private int count, fps;

    FrameAnalyzer(Context context) {
        this.context = context.getApplicationContext();
        transforms.setUsingRotationDegrees(true);
        transforms.setUsingCropRect(false);
    }

    void analyze(ImageProxy image, double focal, Source source, TrackingSession session,
                 Consumer<Frame> onResult, Consumer<String> onFailure) {
        if (source == null) return;
        try {
            if (opened != source) {
                close();
                opened = source;
                estimator = source.model().open(context);
                windowStart = SystemClock.elapsedRealtimeNanos();
                count = fps = 0;
            }
            if (estimator == null) return; // An initialization or inference failure needs explicit retry.
            long start = SystemClock.elapsedRealtimeNanos();
            var transform = transforms.getOutputTransform(image);
            var info = image.getImageInfo();
            boolean approximate = !(focal > 0 && Double.isFinite(focal));
            if (approximate) focal = 1.05 * Math.hypot(image.getWidth(), image.getHeight());
            Bitmap upright = rotate(image.toBitmap(), info.getRotationDegrees());
            Observation pose;
            try {
                pose = estimator.estimate(upright, info.getTimestamp(), focal);
            } finally {
                if (!upright.isRecycled()) upright.recycle();
            }
            var result = session == null ? null : session.process(pose);
            long end = SystemClock.elapsedRealtimeNanos();
            count++;
            if (end - windowStart >= 1_000_000_000L) {
                fps = (int) Math.round(count * 1e9 / (end - windowStart));
                windowStart = end;
                count = 0;
            }
            onResult.accept(new Frame(source, session, pose, transform, result, approximate, fps,
                    (int) ((end - start) / 1_000_000L)));
        } catch (RuntimeException | LinkageError error) {
            Log.e("PocketFBT", "Analysis failed for " + source.model(), error);
            close();
            opened = source;
            onFailure.accept("模型运行失败，请切换模型或重新打开相机");
        }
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
        if (estimator != null) estimator.close();
        estimator = null;
        opened = null;
    }
}
