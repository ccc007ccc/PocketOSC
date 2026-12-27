package io.pocketosc.solve;

import io.pocketosc.core.Joint;
import io.pocketosc.core.Vec3;
import io.pocketosc.solve.PoseSolver.CalibrationHint;

import static io.pocketosc.core.Joint.*;

/** A fixed camera-to-room transform estimated once from an upright, front-facing stance. */
final class StandingCalibration {
    private static final long DURATION_NS = 1_000_000_000L;
    private static final long MAX_INTERRUPTION_NS = 150_000_000L;
    private static final double MAX_DRIFT_METRES = 0.18;
    private static final double MIN_ALIGNMENT = Math.cos(Math.toRadians(25));
    private static final int MIN_SAMPLES = 8;

    private final double height;
    final double ankleHeight;
    private long start;
    private long lastValid, interrupted;
    private boolean paused;
    private int count;
    private double progress;
    private Vec3 ankles = Vec3.ZERO;
    private Vec3 hips = Vec3.ZERO;
    private int fullSamples;
    private boolean estimatedFloor;
    private CalibrationHint hint = CalibrationHint.FRAME;
    private Vec3 shoulders = Vec3.ZERO;
    private Vec3 lateral = Vec3.ZERO;
    private Vec3 initialHips, initialLateral;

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

    boolean estimatedFloor() { return estimatedFloor; }
    CalibrationHint hint() { return hint; }

    void reset() {
        reset(CalibrationHint.FRAME);
    }

    private void reset(CalibrationHint reason) {
        hint = reason;
        count = 0;
        interrupted = 0;
        paused = false;
        progress = 0;
        ankles = shoulders = hips = lateral = Vec3.ZERO;
        fullSamples = 0;
        estimatedFloor = false;
        head = null;
    }

    // Missing landmarks may briefly pause the timer. Never count an unobserved interval
    // towards the stance, or combine sparse sightings into a calibration.
    void missing(long time, CalibrationHint reason) {
        if (count == 0 || time - lastValid > MAX_INTERRUPTION_NS - interrupted) {
            reset(reason);
            return;
        }
        hint = reason;
        paused = true;
    }

    void observe(CameraPose pose, long time) {
        boolean left = pose.point(LEFT_ANKLE) != null;
        boolean rightLeg = pose.point(RIGHT_ANKLE) != null;
        boolean torso = pose.point(LEFT_SHOULDER) != null && pose.point(RIGHT_SHOULDER) != null;
        if (!torso && !(left && rightLeg)) {
            missing(time, CalibrationHint.FRAME);
            return;
        }
        if ((left && pose.point(LEFT_KNEE) == null) || (rightLeg && pose.point(RIGHT_KNEE) == null)) {
            missing(time, CalibrationHint.LEGS);
            return;
        }
        if ((left && !straight(pose, LEFT_HIP, LEFT_KNEE, LEFT_ANKLE))
                || (rightLeg && !straight(pose, RIGHT_HIP, RIGHT_KNEE, RIGHT_ANKLE))) {
            reset(CalibrationHint.LEGS);
            return;
        }

        Vec3 a = left && rightLeg ? pose.midpoint(LEFT_ANKLE, RIGHT_ANKLE) : null;
        Vec3 h = pose.midpoint(LEFT_HIP, RIGHT_HIP);
        // When a small room clips the shoulders, estimate the standing reference from the legs.
        Vec3 s = torso ? pose.midpoint(LEFT_SHOULDER, RIGHT_SHOULDER)
                : a.add(h.subtract(a).scale(0.77 / 0.495));
        Vec3 span = s.subtract(a == null ? h : a);
        Vec3 hipLine = pose.point(RIGHT_HIP).subtract(pose.point(LEFT_HIP));
        Vec3 across = torso ? hipLine.add(pose.point(RIGHT_SHOULDER).subtract(pose.point(LEFT_SHOULDER)))
                : hipLine.scale(2);
        Vec3 stance = a == null ? null : pose.point(RIGHT_ANKLE).subtract(pose.point(LEFT_ANKLE));
        // Camera x points to the viewer's right, opposite a facing player's right.
        if (span.length() < (a == null ? 0.2 : 0.5) || span.y() > -0.75 * span.length()
                || across.x() > -0.25 || across.x() > -0.75 * across.length()) {
            reset(CalibrationHint.FACE);
            return;
        }
        if (stance != null && (stance.x() > -0.04 || Math.abs(stance.dot(span.normalized())) > 0.10)) {
            reset(CalibrationHint.STANCE);
            return;
        }
        if (paused) {
            interrupted += time - lastValid;
            if (interrupted > MAX_INTERRUPTION_NS) reset();
            paused = false;
        }
        // Running means follow a slow sidestep. Turning in place barely changes any
        // midpoint. Keep the initial hip position and direction for the whole hold.
        boolean moved = count > 0 && (h.subtract(initialHips).length() > MAX_DRIFT_METRES
                || initialLateral.dot(across.normalized()) < MIN_ALIGNMENT
                || h.subtract(hips).length() > MAX_DRIFT_METRES
                || s.subtract(shoulders).length() > MAX_DRIFT_METRES
                || (a != null && fullSamples > 0 && a.subtract(ankles).length() > MAX_DRIFT_METRES));
        if (moved) reset();
        if (count == 0) {
            start = time;
            initialHips = h;
            initialLateral = across.normalized();
        }
        lastValid = time;
        // A single-frame reset is too brief to read on the phone or the polling controller.
        hint = moved || (hint == CalibrationHint.MOTION && time - start < 400_000_000L)
                ? CalibrationHint.MOTION : CalibrationHint.HOLD;
        count++;
        if (a != null) ankles = ankles.add(a.subtract(ankles).scale(1.0 / ++fullSamples));
        hips = accumulate(hips, h);
        shoulders = accumulate(shoulders, s);
        lateral = accumulate(lateral, across);
        progress = Math.min(1, Math.min((time - start - interrupted) / (double) DURATION_NS,
                count / (double) MIN_SAMPLES));
        if (progress < 1) return;

        // A fluctuating ankle at the edge must not restart the timer. Use one reference
        // for the whole session. The inferred floor never creates a foot tracker.
        estimatedFloor = fullSamples * 2 < count;
        if (estimatedFloor) {
            Vec3 trunk = shoulders.subtract(hips);
            if (trunk.length() < 0.2 || trunk.y() > -0.75 * trunk.length()) { reset(CalibrationHint.FACE); return; }
            ankles = shoulders.subtract(trunk.scale(0.77 / 0.275));
        }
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
        Vec3 thigh = pose.point(knee).subtract(pose.point(hip));
        Vec3 shin = pose.point(ankle).subtract(pose.point(knee));
        return thigh.length() > 0.1 && shin.length() > 0.1
                && thigh.dot(shin) >= 0.8 * thigh.length() * shin.length();
    }
}
