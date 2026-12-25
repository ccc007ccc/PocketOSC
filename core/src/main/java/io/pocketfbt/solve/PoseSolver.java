package io.pocketfbt.solve;

import io.pocketfbt.core.Joint;
import io.pocketfbt.core.Observation;
import io.pocketfbt.core.Quat;
import io.pocketfbt.core.Tracker;
import io.pocketfbt.core.TrackingFrame;
import io.pocketfbt.core.Vec3;

import static io.pocketfbt.core.Joint.*;

/** Single-threaded solver for one stationary camera. Reset on camera, model or player change. */
public final class PoseSolver {
    private static final long HISTORY_NS = 250_000_000L;
    private static final Vec3 UP = new Vec3(0, 1, 0);
    private static final Vec3 RIGHT = new Vec3(1, 0, 0);

    private final StandingCalibration calibration;
    private final TrackerFilter waist = new TrackerFilter();
    private final TrackerFilter left = new TrackerFilter();
    private final TrackerFilter right = new TrackerFilter();
    private long lastInput = Long.MIN_VALUE;
    private long lastOutput;

    public PoseSolver(double heightMeters) {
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

    /** Returns null during setup, for stale frames, or if the waist or either foot cannot be trusted. */
    public TrackingFrame update(Observation observation) {
        long time = observation.timestampNanos();
        if (time <= lastInput) return null;
        if (!calibrated() && lastInput != Long.MIN_VALUE && time - lastInput > HISTORY_NS) calibration.reset();
        lastInput = time;
        if (waist.previous != null && time - lastOutput > HISTORY_NS) clearMotion();

        CameraPose pose = CameraPose.reconstruct(observation);
        if (pose == null) {
            if (!calibrated()) calibration.reset();
            return null;
        }
        if (!calibrated()) {
            calibration.observe(pose, time);
            if (!calibrated()) return null;
        }

        Vec3 hips = calibration.room(pose.midpoint(LEFT_HIP, RIGHT_HIP));
        Vec3 l = calibration.room(pose.point(LEFT_ANKLE));
        Vec3 r = calibration.room(pose.point(RIGHT_ANKLE));
        Vec3 across = calibration.room(pose.point(RIGHT_HIP)).subtract(calibration.room(pose.point(LEFT_HIP)));
        Vec3 forward = across.cross(UP);
        if (forward.length() < 0.04 || across.length() > 0.7 || l.y() < -0.25 || r.y() < -0.25) return null;
        if (waist.previous != null && time - lastOutput < 120_000_000L && looksSwapped(across, l, r)) return null;

        // The hip line gives yaw and roll. Pitch is underdetermined, keep the pelvis upright.
        Vec3 x = across.normalized();
        Vec3 z = forward.normalized();
        Quat pelvis = Quat.fromBasis(x, z.cross(x), z);
        Quat leftRotation = footRotation(pose, LEFT_HEEL, LEFT_TOE, left, pelvis);
        Quat rightRotation = footRotation(pose, RIGHT_HEEL, RIGHT_TOE, right, pelvis);
        double dt = waist.previous == null ? 0 : (time - lastOutput) * 1e-9;
        lastOutput = time;
        return new TrackingFrame(time, waist.apply(hips, pelvis, dt, 0),
                left.apply(l, leftRotation, dt, calibration.ankleHeight),
                right.apply(r, rightRotation, dt, calibration.ankleHeight));
    }

    private void clearMotion() {
        waist.clear();
        left.clear();
        right.clear();
    }

    private boolean looksSwapped(Vec3 across, Vec3 l, Vec3 r) {
        if (waist.previous.rotation().rotate(RIGHT).dot(across.normalized()) < -0.5) return true;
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
        if (foot.previous != null && lastInput - foot.lastDirection <= HISTORY_NS) return foot.previous.rotation();
        return pelvis;
    }

    private static final class TrackerFilter {
        private Tracker previous;
        private long lastDirection;
        private Vec3 anchor;
        private double stillSeconds;

        void clear() {
            previous = null;
            lastDirection = 0;
            anchor = null;
            stillSeconds = 0;
        }

        Tracker apply(Vec3 measured, Quat rotation, double dt, double ankleHeight) {
            Vec3 position = measured;
            if (previous != null) {
                Vec3 delta = measured.subtract(previous.position());
                double speed = delta.length() / dt;
                // Faster movements get a higher cut-off, independent of the camera frame rate.
                double cutoff = 2.5 + Math.min(10, speed * 4);
                double alpha = 1 - Math.exp(-2 * Math.PI * cutoff * dt);
                position = previous.position().add(delta.scale(alpha));
                rotation = previous.rotation().slerp(rotation, 1 - Math.exp(-2 * Math.PI * 7 * dt));
                if (ankleHeight > 0) {
                    if (anchor != null && (measured.y() - ankleHeight > 0.045
                            || measured.subtract(anchor).length() > 0.065)) {
                        anchor = null;
                        stillSeconds = 0;
                    }
                    if (anchor == null) {
                        if (speed < 0.28 && Math.abs(measured.y() - ankleHeight) < 0.025) {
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
            previous = new Tracker(position, rotation);
            return previous;
        }
    }
}
