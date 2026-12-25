package io.pocketfbt;

import java.util.Arrays;
import io.pocketfbt.core.Joint;
import io.pocketfbt.core.Observation;

/** Visible normalized points for both previews. Never feeds predictions back to the solver. */
final class Skeleton {
    private static final Joint[] JOINTS = Joint.values();
    private final float[] u = new float[JOINTS.length], v = new float[JOINTS.length];
    private final boolean[] seen = new boolean[JOINTS.length];
    private long time;
    private int width, height;

    int width() { return width; }
    int height() { return height; }
    boolean visible(Joint joint) { return seen[joint.ordinal()]; }
    float x(Joint joint) { return u[joint.ordinal()]; }
    float y(Joint joint) { return v[joint.ordinal()]; }

    void clear() {
        Arrays.fill(seen, false);
        width = height = 0;
    }

    void update(Observation pose) {
        double dt = (pose.timestampNanos() - time) * 1e-9;
        if (width != pose.width() || height != pose.height() || dt <= 0 || dt > 0.2) clear();
        time = pose.timestampNanos();
        width = pose.width();
        height = pose.height();
        for (Joint joint : JOINTS) {
            int i = joint.ordinal();
            var mark = pose.get(joint);
            if (mark == null || !mark.visible()) { seen[i] = false; continue; }
            double dx = mark.u() - u[i], dy = mark.v() - v[i];
            double pixels = Math.hypot(dx * width, dy * height);
            double alpha = seen[i] ? 1 - Math.exp(-dt * (9 + Math.min(200, pixels * pixels * 0.24))) : 1;
            u[i] += (float) (dx * alpha);
            v[i] += (float) (dy * alpha);
            seen[i] = true;
        }
    }
}
