package io.pocketfbt.solve;

import io.pocketfbt.core.Joint;
import io.pocketfbt.core.Vec3;

import static io.pocketfbt.core.Joint.*;

/** A fixed camera-to-room transform estimated once from an upright, front-facing stance. */
final class StandingCalibration {
    private static final long DURATION_NS = 1_000_000_000L;
    private static final int MIN_SAMPLES = 8;

    private final double height;
    final double ankleHeight;
    private long start;
    private int count;
    private double progress;
    private Vec3 ankles = Vec3.ZERO;
    private Vec3 shoulders = Vec3.ZERO;
    private Vec3 lateral = Vec3.ZERO;

    private Vec3 right, up, forward, head;
    private double scale;

    StandingCalibration(double height) {
        this.height = height;
        ankleHeight = 0.045 * height;
    }

    Vec3 head() {
        return head;
    }

    double progress() {
        return progress;
    }

    void reset() {
        count = 0;
        progress = 0;
        ankles = shoulders = lateral = Vec3.ZERO;
        head = null;
    }

    void observe(CameraPose pose, long time) {
        if (pose.point(LEFT_SHOULDER) == null || pose.point(RIGHT_SHOULDER) == null
                || pose.point(LEFT_HEEL) == null || pose.point(RIGHT_HEEL) == null
                || pose.point(LEFT_TOE) == null || pose.point(RIGHT_TOE) == null
                || !straight(pose, LEFT_HIP, LEFT_KNEE, LEFT_ANKLE)
                || !straight(pose, RIGHT_HIP, RIGHT_KNEE, RIGHT_ANKLE)) {
            reset();
            return;
        }

        Vec3 a = pose.midpoint(LEFT_ANKLE, RIGHT_ANKLE);
        Vec3 s = pose.midpoint(LEFT_SHOULDER, RIGHT_SHOULDER);
        Vec3 span = s.subtract(a);
        Vec3 across = pose.point(RIGHT_HIP).subtract(pose.point(LEFT_HIP))
                .add(pose.point(RIGHT_SHOULDER).subtract(pose.point(LEFT_SHOULDER)));
        Vec3 stance = pose.point(RIGHT_ANKLE).subtract(pose.point(LEFT_ANKLE));
        // Camera x points to the viewer's right, opposite a facing player's right.
        if (span.length() < 0.5 || span.y() > -0.75 * span.length()
                || across.x() > -0.25 || across.x() > -0.75 * across.length()
                || stance.x() > -0.04 || Math.abs(stance.dot(span.normalized())) > 0.10) {
            reset();
            return;
        }
        if (count > 0 && (a.subtract(ankles).length() > 0.18 || s.subtract(shoulders).length() > 0.18)) {
            reset();
        }
        if (count == 0) start = time;
        count++;
        ankles = accumulate(ankles, a);
        shoulders = accumulate(shoulders, s);
        lateral = accumulate(lateral, across);
        progress = Math.min(1, Math.min((time - start) / (double) DURATION_NS, count / (double) MIN_SAMPLES));
        if (progress < 1) return;

        Vec3 vertical = shoulders.subtract(ankles);
        up = vertical.normalized();
        forward = up.cross(lateral).normalized();
        right = forward.cross(up).normalized();
        // Anthropometric approximations, fixed after setup so crouching cannot rescale the player.
        scale = 0.77 * height / vertical.length();
        head = room(shoulders).add(new Vec3(0, 0.065 * height, 0));
    }

    /** +X to the player's right, +Y up, +Z towards the camera. Floor under the stance is y=0. */
    Vec3 room(Vec3 cameraPoint) {
        Vec3 p = cameraPoint.subtract(ankles).scale(scale);
        return new Vec3(p.dot(right), p.dot(up) + ankleHeight, p.dot(forward));
    }

    private Vec3 accumulate(Vec3 average, Vec3 sample) {
        return average.add(sample.subtract(average).scale(1.0 / count));
    }

    private static boolean straight(CameraPose pose, Joint hip, Joint knee, Joint ankle) {
        if (pose.point(knee) == null) return false;
        Vec3 thigh = pose.point(knee).subtract(pose.point(hip));
        Vec3 shin = pose.point(ankle).subtract(pose.point(knee));
        return thigh.length() > 0.1 && shin.length() > 0.1
                && thigh.dot(shin) >= 0.8 * thigh.length() * shin.length();
    }
}
