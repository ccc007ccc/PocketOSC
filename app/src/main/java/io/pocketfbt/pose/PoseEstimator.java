package io.pocketfbt.pose;

import android.graphics.Bitmap;

import io.pocketfbt.core.Observation;

/** One person per frame. The caller owns the upright, unmirrored bitmap. */
public interface PoseEstimator extends AutoCloseable {
    Observation estimate(Bitmap image, long timestampNanos, double focalPixels);
    @Override void close();
}
