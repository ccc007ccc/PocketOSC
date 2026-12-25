package io.pocketfbt.pose;

import android.graphics.Bitmap;

import io.pocketfbt.core.Observation;

/** One person per upright, unmirrored frame. The model may recycle the bitmap during estimate. */
public interface PoseEstimator extends AutoCloseable {
    Observation estimate(Bitmap image, long timestampNanos, double focalPixels);
    @Override void close();
}
