package io.pocketosc.pose;

import android.graphics.Bitmap;

import io.pocketosc.core.Observation;

/** One person per upright, unmirrored frame. The model may recycle the bitmap during estimate. */
public interface PoseEstimator extends AutoCloseable {
    /** Optional stage timings for on-device diagnostics. */
    interface Profiled extends PoseEstimator {
        long[] timingNanos();
    }

    Observation estimate(Bitmap image, long timestampNanos, double focalPixels);
    @Override void close();
}
