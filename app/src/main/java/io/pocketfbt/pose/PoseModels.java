package io.pocketfbt.pose;

import android.content.Context;

/** Model choices are independent of camera and tracker controls. */
public enum PoseModels {
    FULL("MediaPipe Full"), LITE("MediaPipe Lite"), FIT1("Fit1 · NPU");

    public final String label;
    PoseModels(String label) { this.label = label; }

    public static PoseModels[] available() {
        return HmrSupport.ENABLED ? values() : new PoseModels[]{FULL, LITE};
    }

    public PoseEstimator open(Context context) {
        return switch (this) {
            case FULL, LITE -> new MediaPipePose(context, this == LITE);
            case FIT1 -> HmrSupport.open(context, true);
        };
    }
}
