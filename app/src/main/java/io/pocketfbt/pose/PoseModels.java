package io.pocketfbt.pose;

import android.content.Context;

/** Model choices are independent of camera and tracker controls. */
public enum PoseModels {
    FULL("MediaPipe Full"), LITE("MediaPipe Lite");

    public final String label;
    PoseModels(String label) { this.label = label; }

    public PoseEstimator open(Context context) {
        return new MediaPipePose(context, this == LITE);
    }
}
