package io.pocketosc.solve;

import io.pocketosc.core.Joint;
import io.pocketosc.core.Observation;
import io.pocketosc.core.Quat;
import io.pocketosc.core.Tracker;
import io.pocketosc.core.TrackingFrame;
import io.pocketosc.core.TrackerSelection;
import io.pocketosc.core.Vec3;

import static io.pocketosc.core.Joint.*;

/** Single-threaded solver for one stationary camera. Reset on camera, model or player change. */
public final class PoseSolver {
    private static final long HISTORY_NS = 250_000_000L;
    private static final Vec3 UP = new Vec3(0, 1, 0);
    private static final Vec3 RIGHT = new Vec3(1, 0, 0);

    private final StandingCalibration calibration;
    private final TrackerFilter waist = new TrackerFilter();
    private final TrackerFilter left = new TrackerFilter();
    private final TrackerFilter right = new TrackerFilter();
    private final TrackerFilter leftKnee = new TrackerFilter();
    private final TrackerFilter rightKnee = new TrackerFilter();
    private final TrackerFilter chest = new TrackerFilter();
    private final TrackerFilter leftElbow = new TrackerFilter();
    private final TrackerFilter rightElbow = new TrackerFilter();
    private final TrackerSelection selection;
    private final double height;

    public enum Smoothing {
        STABLE(0.75, 0.9), BALANCED(1.5, 2.0), RESPONSIVE(3.5, 5.0);
        final double positionHz, rotationHz;
        Smoothing(double positionHz, double rotationHz) {
            this.positionHz = positionHz;
            this.rotationHz = rotationHz;
        }
    }

    private volatile Smoothing smoothing = Smoothing.STABLE;

    public void setSmoothing(Smoothing value) {
        smoothing = java.util.Objects.requireNonNull(value);
    }

    public boolean estimatedFloor() { return calibration.estimatedFloor(); }
    public enum CalibrationHint { FRAME, LEGS, FACE, STANCE, MOTION, HOLD }
    public CalibrationHint calibrationHint() { return calibration.hint(); }
    private long lastInput = Long.MIN_VALUE;
    private long lastOutput;

    public PoseSolver(double heightMeters) { this(heightMeters, 5); }

    public PoseSolver(double heightMeters, int points) {
        this(heightMeters, TrackerSelection.preset(points));
    }

    public PoseSolver(double heightMeters, TrackerSelection selection) {
        this.selection = java.util.Objects.requireNonNull(selection);
        height = heightMeters;
        if (!(heightMeters > 0 && heightMeters <= 3)) throw new IllegalArgumentException("Invalid height in metres");
        calibration = new StandingCalibration(heightMeters);
    }

    public boolean calibrated() {
        return calibration.head() != null;
    }

    public double progress() {
        return calibration.progress();
    }

    /** Once calibrated, the approximate head root for a single alignment pulse. Null during setup. */
    public Vec3 calibrationHead() {
        return calibration.head();
    }

    public void reset() {
        calibration.reset();
        lastInput = Long.MIN_VALUE;
        clearMotion();
    }

    /** The waist anchors each frame. Missing ankles drop only their own tracker. */
    public TrackingFrame update(Observation observation) {
        long time = observation.timestampNanos();
        if (time <= lastInput) return null;
        if (!calibrated() && lastInput != Long.MIN_VALUE && time - lastInput > HISTORY_NS) calibration.reset();
        lastInput = time;
        if (waist.previous != null && time - lastOutput > HISTORY_NS) clearMotion();

        CameraPose pose = CameraPose.reconstruct(observation);
        if (pose == null) {
            if (!calibrated()) calibration.missing(time, CalibrationHint.FRAME);
            return null;
        }
        if (!calibrated()) {
            calibration.observe(pose, time);
            if (!calibrated()) return null;
        }

        Vec3 hips = calibration.room(pose.midpoint(LEFT_HIP, RIGHT_HIP));
        Vec3 l = ankle(pose, LEFT_ANKLE);
        Vec3 r = ankle(pose, RIGHT_ANKLE);
        Vec3 across = calibration.room(pose.point(RIGHT_HIP)).subtract(calibration.room(pose.point(LEFT_HIP)));
        Vec3 forward = across.cross(UP);
        if (forward.length() < 0.04 || across.length() > 0.7) return null;
        if (waist.previous != null && time - lastOutput < 120_000_000L && looksSwapped(across, l, r)) return null;

        // The hip line gives yaw and roll. Pitch is underdetermined, keep the pelvis upright.
        Vec3 x = across.normalized();
        Vec3 z = forward.normalized();
        Quat pelvis = Quat.fromBasis(x, z.cross(x), z);
        Smoothing mode = smoothing;
        lastOutput = time;
        // Keep the waist and both feet as internal references for swap detection even
        // in sparse layouts. A hidden reference must never reach the OSC sender.
        Tracker center = waist.apply(hips, pelvis, time, 0, mode);
        Tracker leftFoot = foot(pose, l, LEFT_HEEL, LEFT_TOE, left, pelvis, mode);
        Tracker rightFoot = foot(pose, r, RIGHT_HEEL, RIGHT_TOE, right, pelvis, mode);
        var frame = new TrackingFrame(time, selection.includes(1) ? center : null,
                selection.includes(2) ? leftFoot : null, selection.includes(3) ? rightFoot : null,
                selection.includes(4) ? knee(pose, LEFT_HIP, LEFT_KNEE, leftKnee, x, mode) : null,
                selection.includes(5) ? knee(pose, RIGHT_HIP, RIGHT_KNEE, rightKnee, x, mode) : null,
                selection.includes(6) ? chest(pose, hips, mode) : null,
                selection.includes(7) ? elbow(pose, LEFT_SHOULDER, LEFT_ELBOW, leftElbow, x, mode) : null,
                selection.includes(8) ? elbow(pose, RIGHT_SHOULDER, RIGHT_ELBOW, rightElbow, x, mode) : null);
        return frame.mask() == 0 ? null : frame;
    }

    // VRChat attaches an elbow tracker to the upper arm. Transport the cuff's
    // right axis along the shortest rotation from vertical to the upper arm.
    private Tracker elbow(CameraPose pose, Joint shoulder, Joint joint, TrackerFilter filter,
                          Vec3 side, Smoothing mode) {
        if (pose.point(shoulder) == null || pose.point(joint) == null) return filter.missing();
        Vec3 position = calibration.room(pose.point(joint));
        Vec3 arm = calibration.room(pose.point(shoulder)).subtract(position);
        if (arm.length() < 0.08 * height || arm.length() > 0.30 * height) return filter.missing();
        // A virtual cuff sits on the upper arm just above the joint.
        position = position.add(arm.scale(0.16));
        Vec3 y = arm.normalized();
        Vec3 lateral = new Vec3(side.x(), 0, side.z()).normalized();
        if (y.y() > -.98) {
            // No sudden flip when a bent arm passes directly in front of the camera.
            lateral = lateral.subtract(UP.add(y).scale(lateral.dot(y) / (1 + y.y())));
        } else if (filter.previous != null) {
            lateral = filter.previous.rotation().rotate(RIGHT);
        }
        return segment(filter, position, arm, lateral, mode);
    }

    // A tracker just above the knee is attached to the thigh. Derive the long axis from
    // hip to knee, using the pelvis for twist. This stays defined with a straight leg
    // and does not require the ankle to be visible.
    private Tracker knee(CameraPose pose, Joint hip, Joint joint, TrackerFilter filter, Vec3 side, Smoothing mode) {
        if (pose.point(joint) == null) return filter.missing();
        Vec3 position = calibration.room(pose.point(joint));
        Vec3 thigh = calibration.room(pose.point(hip)).subtract(position);
        double length = thigh.length();
        if (length < 0.12 * height || length > 0.41 * height || position.y() < -0.08) return filter.missing();
        return segment(filter, position, thigh, side, mode);
    }

    private Tracker chest(CameraPose pose, Vec3 hips, Smoothing mode) {
        if (pose.point(LEFT_SHOULDER) == null || pose.point(RIGHT_SHOULDER) == null) return chest.missing();
        Vec3 a = calibration.room(pose.point(LEFT_SHOULDER));
        Vec3 b = calibration.room(pose.point(RIGHT_SHOULDER));
        Vec3 trunk = a.add(b).scale(0.5).subtract(hips);
        Vec3 side = b.subtract(a);
        double width = side.length(), length = trunk.length();
        if (width < 0.10 * height || width > 0.40 * height || length < 0.14 * height
                || length > 0.45 * height) return chest.missing();
        return segment(chest, hips.add(trunk.scale(0.76)), trunk, side.normalized(), mode);
    }

    private Tracker segment(TrackerFilter filter, Vec3 position, Vec3 axis, Vec3 side, Smoothing mode) {
        Vec3 y = axis.normalized();
        Vec3 z = side.cross(y);
        // Very small cross products make twist unobservable. Never invent a half turn.
        if (z.length() < 0.22) return filter.missing();
        z = z.normalized();
        Quat rotation = Quat.fromBasis(y.cross(z), y, z);
        if (filter.previous != null && lastInput - filter.lastTime < 100_000_000L
                && position.subtract(filter.previous.position()).length() > 0.22 * height) {
            return filter.missing();
        }
        return filter.apply(position, rotation, lastInput, 0, mode);
    }

    private Vec3 ankle(CameraPose pose, Joint joint) {
        if (pose.point(joint) == null) return null;
        Vec3 p = calibration.room(pose.point(joint));
        return p.y() < -0.25 ? null : p;
    }

    private Tracker foot(CameraPose pose, Vec3 p, Joint heel, Joint toe, TrackerFilter filter,
                         Quat pelvis, Smoothing mode) {
        if (p == null) {
            filter.clear();
            return null;
        }
        return filter.apply(p, footRotation(pose, heel, toe, filter, pelvis), lastInput,
                calibration.ankleHeight, mode);
    }

    private void clearMotion() {
        waist.clear();
        left.clear();
        right.clear();
        leftKnee.clear();
        rightKnee.clear();
        chest.clear();
        leftElbow.clear();
        rightElbow.clear();
    }

    private boolean looksSwapped(Vec3 across, Vec3 l, Vec3 r) {
        if (waist.previous.rotation().rotate(RIGHT).dot(across.normalized()) < -0.5) return true;
        if (l == null || r == null || left.previous == null || right.previous == null) return false;
        Vec3 a = left.previous.position();
        Vec3 b = right.previous.position();
        double direct = l.subtract(a).length() + r.subtract(b).length();
        double reversed = l.subtract(b).length() + r.subtract(a).length();
        return direct > reversed + 0.22;
    }

    private Quat footRotation(CameraPose pose, Joint heel, Joint toe, TrackerFilter foot, Quat pelvis) {
        if (pose.point(heel) != null && pose.point(toe) != null) {
            Vec3 forward = calibration.room(pose.point(toe)).subtract(calibration.room(pose.point(heel)));
            Vec3 side = UP.cross(forward);
            if (side.length() > 0.035 && forward.length() < 0.55) {
                Vec3 x = side.normalized();
                Vec3 z = forward.normalized();
                foot.lastDirection = lastInput;
                return Quat.fromBasis(x, z.cross(x), z);
            }
        }
        // A single toe landmark cannot measure roll. Retain a recent heading briefly on occlusion.
        if (foot.previous != null && foot.lastDirection != Long.MIN_VALUE
                && lastInput - foot.lastDirection <= HISTORY_NS) return foot.previous.rotation();
        return pelvis;
    }

    private static final class TrackerFilter {
        private Tracker previous;
        private long lastDirection = Long.MIN_VALUE;
        private long lastTime;
        private Vec3 anchor;
        private double stillSeconds;

        Tracker missing() {
            clear();
            return null;
        }

        void clear() {
            previous = null;
            lastDirection = Long.MIN_VALUE;
            anchor = null;
            stillSeconds = 0;
        }

        // Small alternating errors must not look like rapid motion just because FPS is high.
        // Raise the cutoff on sustained displacement. A large step responds in its first frame.
        private static double gain(double dt, double baseHz, double displacement, double quiet, double fast) {
            double t = Math.max(0, Math.min(1, (displacement - quiet) / (fast - quiet)));
            double hz = baseHz + (13 - baseHz) * t * t * (3 - 2 * t);
            return 1 - Math.exp(-2 * Math.PI * hz * dt);
        }

        Tracker apply(Vec3 measured, Quat rotation, long time, double ankleHeight, Smoothing mode) {
            Vec3 position = measured;
            if (previous != null) {
                double dt = (time - lastTime) * 1e-9;
                Vec3 delta = measured.subtract(previous.position());
                double distance = delta.length();
                double alpha = gain(dt, mode.positionHz, distance, 0.012, 0.095);
                position = previous.position().add(delta.scale(alpha));
                Quat q = previous.rotation();
                double dot = q.x()*rotation.x() + q.y()*rotation.y() + q.z()*rotation.z() + q.w()*rotation.w();
                double angle = Math.toDegrees(2 * Math.acos(Math.min(1, Math.abs(dot))));
                double hz = mode.rotationHz * (anchor == null ? 1 : 0.6);
                rotation = q.slerp(rotation, gain(dt, hz, angle, 3, 24));
                if (ankleHeight > 0) {
                    if (anchor != null && (measured.y() - ankleHeight > 0.045
                            || measured.subtract(anchor).length() > 0.065)) {
                        anchor = null;
                        stillSeconds = 0;
                    }
                    if (anchor == null) {
                        if (distance < 0.020 && Math.abs(measured.y() - ankleHeight) < 0.030) {
                            stillSeconds += dt;
                            if (stillSeconds >= 0.09) anchor = new Vec3(position.x(), ankleHeight, position.z());
                        } else {
                            stillSeconds = 0;
                        }
                    }
                    if (anchor != null) position = anchor;
                }
            }
            if (ankleHeight > 0 && position.y() < ankleHeight) {
                position = new Vec3(position.x(), ankleHeight, position.z());
            }
            lastTime = time;
            previous = new Tracker(position, rotation);
            return previous;
        }
    }
}
