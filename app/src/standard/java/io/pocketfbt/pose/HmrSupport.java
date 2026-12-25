package io.pocketfbt.pose;

import android.content.Context;

/** No research libraries or weights in the standard build. */
public final class HmrSupport {
    private HmrSupport() {}
    public static final boolean ENABLED = false;
    public static PoseEstimator open(Context context, boolean npu) {
        throw new UnsupportedOperationException("InstantHMR requires the optional research build");
    }
}
