package io.pocketosc.solve;

import io.pocketosc.core.Joint;
import io.pocketosc.core.Landmark;
import io.pocketosc.core.Observation;
import io.pocketosc.core.TrackingFrame;
import io.pocketosc.core.TrackerSelection;
import io.pocketosc.core.Vec3;
import java.util.EnumMap;
import java.util.Map;
import org.junit.Test;

import static io.pocketosc.core.Joint.*;
import static org.junit.Assert.*;

public class PoseSolverTest {
    private static final double HEIGHT = 1.8;
    private static final double FOOT = HEIGHT * 0.045;
    private static final Vec3 FORWARD = new Vec3(0, 0, 1);
    private static final long PERIOD = 40_000_000L;
    private final PoseSolver solver = new PoseSolver(HEIGHT);
    private final Map<Joint, Vec3> room = new EnumMap<>(Joint.class);
    private Vec3 translation = Vec3.ZERO;

    public PoseSolverTest() {
        room.put(LEFT_SHOULDER, new Vec3(-0.23, 0.815 * HEIGHT, 0));
        room.put(RIGHT_SHOULDER, new Vec3(0.23, 0.815 * HEIGHT, 0));
        room.put(LEFT_HIP, new Vec3(-0.14, 0.54 * HEIGHT, 0));
        room.put(RIGHT_HIP, new Vec3(0.14, 0.54 * HEIGHT, 0));
        room.put(LEFT_KNEE, new Vec3(-0.15, 0.27 * HEIGHT, 0));
        room.put(RIGHT_KNEE, new Vec3(0.15, 0.27 * HEIGHT, 0));
        room.put(LEFT_ANKLE, new Vec3(-0.16, FOOT, 0));
        room.put(RIGHT_ANKLE, new Vec3(0.16, FOOT, 0));
        room.put(LEFT_HEEL, new Vec3(-0.16, 0, -0.06));
        room.put(RIGHT_HEEL, new Vec3(0.16, 0, -0.06));
        room.put(LEFT_TOE, new Vec3(-0.16, 0, 0.17));
        room.put(RIGHT_TOE, new Vec3(0.16, 0, 0.17));
    }

    // A camera off the body centreline, with an independent image projection. Translation
    // is intentionally absent from the model's hip-relative points, as with Pose Landmarker.
    private Observation image(int frame) {
        Map<Joint, Landmark> marks = new EnumMap<>(Joint.class);
        Vec3 camera = new Vec3(0.13, 1.20, 3.2);
        Vec3 pelvis = room.get(LEFT_HIP).add(room.get(RIGHT_HIP)).scale(0.5);
        for (Map.Entry<Joint, Vec3> entry : room.entrySet()) {
            Vec3 position = entry.getValue();
            Vec3 p = camera.subtract(position.add(translation));
            double u = 0.5 + 840 * p.x() / (1280 * p.z());
            double v = 0.5 + 840 * p.y() / (960 * p.z());
            marks.put(entry.getKey(), new Landmark(u, v, pelvis.subtract(position), 1));
        }
        return new Observation(frame * PERIOD, 1280, 960, 840, marks);
    }

    private TrackingFrame calibrate() {
        for (int i = 0; i < 25; i++) assertNull(solver.update(image(i)));
        assertFalse(solver.calibrated());
        assertNull(solver.calibrationHead());
        assertTrue(solver.progress() > 0);
        TrackingFrame first = solver.update(image(25));
        assertNotNull(first);
        assertTrue(solver.calibrated());
        assertEquals(1, solver.progress(), 0);
        return first;
    }

    private static void near(Vec3 expected, Vec3 actual, double tolerance) {
        assertEquals(expected.x(), actual.x(), tolerance);
        assertEquals(expected.y(), actual.y(), tolerance);
        assertEquals(expected.z(), actual.z(), tolerance);
    }

    @Test public void frontFacingStancePreservesSidesAndGroundWithoutNose() {
        TrackingFrame first = calibrate();
        assertEquals(25 * PERIOD, first.timestampNanos());
        near(new Vec3(0, HEIGHT * 0.88, 0), solver.calibrationHead(), 1e-6);
        near(new Vec3(0, HEIGHT * 0.54, 0), first.waist().position(), 1e-6);
        near(room.get(LEFT_ANKLE), first.leftFoot().position(), 1e-6);
        near(room.get(RIGHT_ANKLE), first.rightFoot().position(), 1e-6);
        near(FORWARD, first.waist().rotation().rotate(FORWARD), 1e-6);
        near(FORWARD, first.leftFoot().rotation().rotate(FORWARD), 1e-6);
    }

    @Test public void calibrationExplainsWhyItIsWaiting() {
        solver.update(new Observation(0, 1280, 960, 840, Map.of()));
        assertEquals(PoseSolver.CalibrationHint.FRAME, solver.calibrationHint());
        Vec3 knee = room.remove(LEFT_KNEE);
        assertNull(solver.update(image(1)));
        assertEquals(PoseSolver.CalibrationHint.LEGS, solver.calibrationHint());
        room.put(LEFT_KNEE, knee);
        Vec3 ankle = room.put(LEFT_ANKLE, new Vec3(0.14, FOOT, 0));
        assertNull(solver.update(image(2)));
        assertEquals(PoseSolver.CalibrationHint.STANCE, solver.calibrationHint());
        room.put(LEFT_ANKLE, ankle);
        assertNull(solver.update(image(3)));
        assertEquals(PoseSolver.CalibrationHint.HOLD, solver.calibrationHint());
        room.replaceAll((joint, p) -> new Vec3(-p.x(), p.y(), p.z()));
        assertNull(solver.update(image(4)));
        assertEquals(PoseSolver.CalibrationHint.FACE, solver.calibrationHint());
    }

    @Test public void briefOcclusionPausesRatherThanCompletesCalibration() {
        for (int i = 0; i <= 20; i++) assertNull(solver.update(image(i)));
        assertEquals(0.8, solver.progress(), 1e-6);
        assertNull(solver.update(new Observation(21 * PERIOD, 1280, 960, 840, Map.of())));
        assertEquals(PoseSolver.CalibrationHint.FRAME, solver.calibrationHint());
        assertEquals(0.8, solver.progress(), 1e-6);
        for (int i = 22; i < 27; i++) assertNull(solver.update(image(i)));
        assertNotNull(solver.update(image(27)));
        near(room.get(LEFT_ANKLE), solver.update(image(28)).leftFoot().position(), 1e-6);
    }

    @Test public void repeatedOrLongOcclusionAndRealMovementRestartCalibration() {
        for (int i = 0; i <= 10; i++) solver.update(image(i));
        Vec3 knee = room.remove(LEFT_KNEE);
        solver.update(image(11));
        assertEquals(PoseSolver.CalibrationHint.LEGS, solver.calibrationHint());
        assertEquals(0.4, solver.progress(), 1e-6);
        room.put(LEFT_KNEE, knee);
        solver.update(image(12));
        solver.update(new Observation(13 * PERIOD, 1280, 960, 840, Map.of()));
        solver.update(image(14));
        assertEquals(0, solver.progress(), 0);
        solver.update(image(15));
        for (int i = 16; i <= 19; i++) solver.update(new Observation(i * PERIOD, 1280, 960, 840, Map.of()));
        assertEquals(0, solver.progress(), 0);
        for (int i = 20; i <= 30; i++) solver.update(image(i));
        translation = new Vec3(0.28, 0, 0);
        solver.update(image(31));
        assertEquals(0, solver.progress(), 0);
        solver.update(image(32));
        assertEquals(PoseSolver.CalibrationHint.MOTION, solver.calibrationHint());
        for (int i = 33; i < 56; i++) assertNull(solver.update(image(i)));
        assertNotNull(solver.update(image(56)));
    }

    @Test public void movementTowardsCameraComesFromPerspective() {
        calibrate();
        translation = new Vec3(0.25, 0, 0.5);
        TrackingFrame pose = null;
        for (int i = 26; i < 46; i++) pose = solver.update(image(i));
        near(new Vec3(0.25, HEIGHT * 0.54, 0.5), pose.waist().position(), 0.01);
        near(room.get(RIGHT_ANKLE).add(translation), pose.rightFoot().position(), 0.01);
    }

    @Test public void aSlowThirtyCentimetreSidestepCannotCalibrateAgainstItsOwnAverage() {
        for (int i = 0; i <= 25; i++) {
            translation = new Vec3(0.30 * i / 25, 0, 0);
            assertNull(solver.update(image(i)));
        }
        assertFalse(solver.calibrated());
        assertTrue(solver.progress() < 0.5);
        for (int i = 26; i <= 51; i++) solver.update(image(i));
        assertTrue(solver.calibrated());
    }

    @Test public void turningInPlaceRestartsTheHoldEvenWhenTheHipsStayCentered() {
        var standing = new EnumMap<>(room);
        for (int i = 0; i <= 25; i++) {
            double angle = Math.toRadians(2 * i - 25);
            double c = Math.cos(angle), s = Math.sin(angle);
            standing.forEach((joint, p) -> room.put(joint, new Vec3(
                    c * p.x() + s * p.z(), p.y(), c * p.z() - s * p.x())));
            assertNull(solver.update(image(i)));
        }
        assertFalse(solver.calibrated());
        for (int i = 26; i <= 51; i++) solver.update(image(i));
        assertTrue(solver.calibrated());
    }

    @Test public void minorSwayAndIntermittentlyVisibleShouldersDoNotRestartTheHold() {
        Vec3 left = room.get(LEFT_SHOULDER), right = room.get(RIGHT_SHOULDER);
        for (int i = 0; i <= 25; i++) {
            translation = new Vec3(0.03 * Math.sin(i), 0, 0.02 * Math.cos(i));
            if (i % 2 == 0) {
                room.remove(LEFT_SHOULDER);
                room.remove(RIGHT_SHOULDER);
            } else {
                room.put(LEFT_SHOULDER, left);
                room.put(RIGHT_SHOULDER, right);
            }
            solver.update(image(i));
        }
        assertTrue(solver.calibrated());
    }

    @Test public void calibrationRemovesFixedCameraRoll() {
        double c = 0.96, s = 0.28;
        TrackingFrame result = null;
        for (int i = 0; i <= 25; i++) {
            Observation source = image(i);
            Map<Joint, Landmark> rolled = new EnumMap<>(Joint.class);
            for (Map.Entry<Joint, Landmark> entry : source.joints().entrySet()) {
                Landmark mark = entry.getValue();
                Vec3 p = mark.point();
                double u = (mark.u() - 0.5) * source.width();
                double v = (mark.v() - 0.5) * source.height();
                Vec3 q = new Vec3(c * p.x() - s * p.y(), s * p.x() + c * p.y(), p.z());
                rolled.put(entry.getKey(), new Landmark(0.5 + (c*u - s*v) / source.width(),
                        0.5 + (s*u + c*v) / source.height(), q, 1));
            }
            result = solver.update(new Observation(source.timestampNanos(), 1280, 960, 840, rolled));
        }
        assertNotNull(result);
        near(room.get(LEFT_ANKLE), result.leftFoot().position(), 1e-6);
        near(room.get(RIGHT_ANKLE), result.rightFoot().position(), 1e-6);
        near(new Vec3(0, 1, 0), result.waist().rotation().rotate(new Vec3(0, 1, 0)), 1e-6);
    }

    @Test public void degenerateProjectionStopsOutputAndClippingDropsOnlyTheAffectedFoot() {
        calibrate();
        Observation sample = image(26);
        Map<Joint, Landmark> marks = new EnumMap<>(Joint.class);
        for (Map.Entry<Joint, Landmark> e : sample.joints().entrySet()) {
            marks.put(e.getKey(), new Landmark(0.5, 0.5, e.getValue().point(), 1));
        }
        assertNull(solver.update(new Observation(sample.timestampNanos(), 1280, 960, 840, marks)));
        assertNull(solver.update(new Observation(27 * PERIOD, 1280, 960, Double.NaN, sample.joints())));
        marks.putAll(sample.joints());
        marks.put(LEFT_ANKLE, new Landmark(0.4, 1.12, sample.get(LEFT_ANKLE).point(), 1));
        var clipped = solver.update(new Observation(28 * PERIOD, 1280, 960, 840, marks));
        assertNull(clipped.leftFoot());
        assertNotNull(clipped.rightFoot());
        assertNotNull(solver.update(image(29)));
    }

    @Test public void plantedFootResistsSmallJitterAndReleasesAtLift() {
        calibrate();
        for (int i = 26; i <= 30; i++) solver.update(image(i));
        translation = new Vec3(0.02, 0, 0.02);
        TrackingFrame planted = solver.update(image(31));
        near(room.get(LEFT_ANKLE), planted.leftFoot().position(), 1e-6);
        Vec3 lift = new Vec3(0, 0.25, 0);
        for (Joint joint : new Joint[]{LEFT_ANKLE, LEFT_HEEL, LEFT_TOE}) {
            room.put(joint, room.get(joint).add(lift));
        }
        TrackingFrame moving = solver.update(image(32));
        assertTrue(moving.leftFoot().position().y() > FOOT + 0.18);
        near(room.get(RIGHT_ANKLE), moving.rightFoot().position(), 1e-6);
    }

    @Test public void crouchingKeepsTheCalibratedScale() {
        calibrate();
        for (Joint j : new Joint[]{LEFT_SHOULDER, RIGHT_SHOULDER, LEFT_HIP, RIGHT_HIP}) {
            room.put(j, room.get(j).subtract(new Vec3(0, 0.3, 0)));
        }
        room.put(LEFT_KNEE, new Vec3(-0.15, 0.35, 0.24));
        room.put(RIGHT_KNEE, new Vec3(0.15, 0.35, 0.24));
        TrackingFrame pose = solver.update(image(35));
        near(new Vec3(0, HEIGHT * 0.54 - 0.3, 0), pose.waist().position(), 1e-6);
        near(room.get(LEFT_ANKLE), pose.leftFoot().position(), 1e-6);
        solver.reset();
        for (int i = 0; i < 40; i++) assertNull(solver.update(image(i)));
        assertFalse(solver.calibrated());
    }

    @Test public void declinesOldFramesAndCanRestartWithANewClock() {
        calibrate();
        assertNull(solver.update(image(25)));
        assertNull(solver.update(image(24)));
        Vec3 ankle = room.remove(LEFT_ANKLE);
        assertNull(solver.update(image(26)).leftFoot());
        room.put(LEFT_ANKLE, ankle);
        assertNotNull(solver.update(image(27)).leftFoot());
        solver.reset();
        assertNull(solver.calibrationHead());
        assertEquals(0, solver.progress(), 0);
        calibrate();
    }

    @Test public void temporaryLossOfFootHeadingUsesRecentDirectionThenPelvis() {
        calibrate();
        room.put(LEFT_TOE, room.get(LEFT_HEEL).add(new Vec3(0.22, 0, 0)));
        TrackingFrame pivot = solver.update(image(35));
        near(new Vec3(1, 0, 0), pivot.leftFoot().rotation().rotate(FORWARD), 1e-6);
        room.remove(LEFT_TOE);
        TrackingFrame hidden = solver.update(image(36));
        near(new Vec3(1, 0, 0), hidden.leftFoot().rotation().rotate(FORWARD), 1e-6);
        TrackingFrame expired = solver.update(image(45));
        near(FORWARD, expired.leftFoot().rotation().rotate(FORWARD), 1e-6);
    }

    @Test public void ignoresSwapsAndLowConfidence() {
        calibrate();
        Vec3 original = room.put(LEFT_ANKLE, room.get(RIGHT_ANKLE));
        room.put(RIGHT_ANKLE, original);
        assertNull(solver.update(image(26)));
        Observation sample = image(35);
        Map<Joint, Landmark> marks = new EnumMap<>(sample.joints());
        Landmark a = marks.get(RIGHT_ANKLE);
        marks.put(RIGHT_ANKLE, new Landmark(a.u(), a.v(), a.point(), 0.01));
        var filtered = solver.update(new Observation(sample.timestampNanos(), 1280, 960, 840, marks));
        assertNull(filtered.rightFoot());
        assertNotNull(filtered.leftFoot());
    }

    @Test public void shouldersAndHipsSufficeFromFirstFrameAndRecoverWithoutChangingScale() {
        var original = new EnumMap<>(room);
        room.keySet().retainAll(java.util.Set.of(LEFT_HIP, RIGHT_HIP, LEFT_SHOULDER, RIGHT_SHOULDER));
        var first = calibrate();
        assertTrue(solver.estimatedFloor());
        near(new Vec3(0, 0.54 * HEIGHT, 0), first.waist().position(), 1e-6);
        assertNull(first.leftFoot());
        assertNull(first.rightFoot());
        for (int i = 26; i < 120; i++) {
            translation = new Vec3(0.25, 0, 0.15);
            var partial = solver.update(image(i));
            assertNull(partial.leftFoot());
            assertNull(partial.rightFoot());
        }
        room.putAll(original);
        var full = solver.update(image(120));
        near(new Vec3(0.25, HEIGHT * 0.54, 0.15), full.waist().position(), 0.001);
        near(room.get(LEFT_ANKLE).add(translation), full.leftFoot().position(), 0.001);
        var missing = new EnumMap<>(image(121).joints());
        missing.remove(RIGHT_HIP);
        assertNull(solver.update(new Observation(121*PERIOD,1280,960,840,missing)));
    }

    @Test public void kneesAreIndependentOfAnklesAndNoStaleChestSurvivesOcclusion() {
        var six = new PoseSolver(HEIGHT, 6);
        var three = new PoseSolver(HEIGHT, 3);
        for (int i = 0; i < 25; i++) { six.update(image(i)); three.update(image(i)); }
        var full = six.update(image(25));
        assertEquals(63, full.mask());
        assertEquals(7, three.update(image(25)).mask());
        near(room.get(LEFT_KNEE), full.leftKnee().position(), 1e-6);
        near(room.get(RIGHT_KNEE), full.rightKnee().position(), 1e-6);
        near(new Vec3(0, HEIGHT * (0.54 + 0.275 * 0.76), 0), full.chest().position(), 1e-6);
        near(FORWARD, full.chest().rotation().rotate(FORWARD), 1e-6);
        room.remove(LEFT_ANKLE);
        room.remove(RIGHT_KNEE);
        var partial = six.update(image(26));
        assertEquals(1 | 4 | 8 | 32, partial.mask());
        assertNull(partial.rightKnee());
        assertNotNull(partial.leftKnee());
        room.put(LEFT_ANKLE, new Vec3(-0.16, FOOT, 0));
        room.remove(LEFT_SHOULDER);
        var hidden = six.update(image(27));
        assertNull(hidden.chest());
        assertEquals(15, hidden.mask());
        assertThrows(IllegalArgumentException.class, () -> new PoseSolver(HEIGHT, 4));
    }

    @Test public void legsAloneCanCalibrateFromTheFirstFrame() {
        room.remove(LEFT_SHOULDER);
        room.remove(RIGHT_SHOULDER);
        var output = calibrate();
        assertFalse(solver.estimatedFloor());
        assertEquals(31, output.mask());
        near(new Vec3(0, 0.54 * HEIGHT, 0), output.waist().position(), 1e-6);
        near(room.get(LEFT_ANKLE), output.leftFoot().position(), 1e-6);
        near(room.get(RIGHT_ANKLE), output.rightFoot().position(), 1e-6);
    }

    @Test public void smoothingSuppressesRestNoiseButAllowsFastStepsAndPivots() {
        calibrate();
        double total = 0;
        TrackingFrame last = null;
        for (int i = 26; i <= 75; i++) {
            translation = new Vec3(0, 0, i % 2 == 0 ? 0.009 : -0.009);
            var pose = solver.update(image(i));
            if (last != null) total += last.waist().position().subtract(pose.waist().position()).length();
            last = pose;
        }
        assertTrue(total / 49 < 0.003);
        translation = new Vec3(0.16, 0, 0);
        room.put(LEFT_TOE, room.get(LEFT_HEEL).add(new Vec3(0.22, 0, 0)));
        var step = solver.update(image(76));
        assertTrue(step.waist().position().x() > 0.14);
        assertTrue(step.leftFoot().rotation().rotate(FORWARD).x() > 0.96);
        solver.setSmoothing(PoseSolver.Smoothing.RESPONSIVE);
        assertNotNull(solver.update(image(77)));
    }

    private void arms() {
        room.put(LEFT_ELBOW, room.get(LEFT_SHOULDER).add(new Vec3(-.08, -.29, .04)));
        room.put(RIGHT_ELBOW, room.get(RIGHT_SHOULDER).add(new Vec3(.06, -.30, .08)));
    }

    @Test public void everyNonemptyMaskUsesFixedIdsAndTheSameBodyReference() {
        arms();
        Observation[] images = new Observation[26];
        for (int i = 0; i <= 25; ++i) images[i] = image(i);
        TrackingFrame all = null;
        for (int mask = 255; mask > 0; --mask) {
            var layout = new TrackerSelection(mask);
            var capture = new PoseSolver(HEIGHT, layout);
            TrackingFrame frame = null;
            for (var input : images) frame = capture.update(input);
            assertNotNull("mask=" + mask, frame);
            assertEquals(mask, frame.mask());
            if (all == null) all = frame;
            for (int id = 1; id <= 8; ++id) {
                assertEquals((mask & 1 << (id - 1)) != 0, layout.includes(id));
                assertEquals(layout.includes(id) ? all.tracker(id) : null, frame.tracker(id));
            }
            assertFalse(layout.includes(0));
            assertFalse(layout.includes(9));
        }
        for (int count : new int[]{1, 3, 5, 6})
            assertEquals((1 << count) - 1, TrackerSelection.preset(count).mask());
        for (int count : new int[]{0, 2, 4, 7, 8, -1})
            assertThrows(IllegalArgumentException.class, () -> TrackerSelection.preset(count));
        for (int mask : new int[]{0, -1, 256, 512, Integer.MIN_VALUE})
            assertThrows(IllegalArgumentException.class, () -> new TrackerSelection(mask));
    }

    @Test public void elbowCuffsAreAboveTheJointAndDoNotHoldOccludedArms() {
        arms();
        var capture = new PoseSolver(HEIGHT, new TrackerSelection(192));
        for (int i = 0; i < 25; ++i) capture.update(image(i));
        var frame = capture.update(image(25));
        assertEquals(192, frame.mask());
        assertNull(frame.waist());
        Vec3 upper = room.get(LEFT_SHOULDER).subtract(room.get(LEFT_ELBOW));
        near(room.get(LEFT_ELBOW).add(upper.scale(.16)), frame.leftElbow().position(), 1e-6);
        near(upper.normalized(), frame.leftElbow().rotation().rotate(new Vec3(0, 1, 0)), 1e-6);
        room.remove(LEFT_ELBOW);
        assertEquals(128, capture.update(image(26)).mask());
        room.put(RIGHT_ELBOW, room.get(RIGHT_SHOULDER));
        assertNull(capture.update(image(27)));
        arms();
        assertEquals(192, capture.update(image(28)).mask());
        capture.reset();
        assertNull(capture.update(image(29)));
    }

    @Test public void waistOnlySurvivesLowerLegLossAfterCalibration() {
        var capture = new PoseSolver(HEIGHT, 1);
        for (int i = 0; i <= 25; ++i) capture.update(image(i));
        room.keySet().removeIf(j -> j != LEFT_HIP && j != RIGHT_HIP && j != LEFT_SHOULDER && j != RIGHT_SHOULDER);
        assertEquals(1, capture.update(image(26)).mask());
        var partial = image(27);
        var joints = new EnumMap<>(partial.joints());
        joints.remove(LEFT_HIP);
        assertNull(capture.update(new Observation(partial.timestampNanos(), 1280, 960, 840, joints)));
    }

    @Test public void lateralAndForwardUpperArmsHaveFiniteRotations() {
        var capture = new PoseSolver(HEIGHT, new TrackerSelection(192));
        room.put(LEFT_ELBOW, room.get(LEFT_SHOULDER).add(new Vec3(-.29, 0, 0)));
        room.put(RIGHT_ELBOW, room.get(RIGHT_SHOULDER).add(new Vec3(0, 0, .31)));
        for (int i = 0; i < 25; ++i) capture.update(image(i));
        var frame = capture.update(image(25));
        near(new Vec3(1,0,0), frame.leftElbow().rotation().rotate(new Vec3(0,1,0)), 1e-6);
        near(new Vec3(0,0,-1), frame.rightElbow().rotation().rotate(new Vec3(0,1,0)), 1e-6);
    }

    @Test public void elbowDoesNotFlipWhilePointingForward() {
        var capture = new PoseSolver(HEIGHT, new TrackerSelection(128));
        arms();
        for (int i = 0; i < 25; ++i) capture.update(image(i));
        for (int i = 0; i <= 60; i++) {
            double angle = Math.toRadians(60 + i);
            Vec3 arm = new Vec3(0, -.3 * Math.cos(angle), .3 * Math.sin(angle));
            room.put(RIGHT_ELBOW, room.get(RIGHT_SHOULDER).add(arm));
            var rotation = capture.update(image(25 + i)).rightElbow().rotation();
            assertTrue(rotation.rotate(new Vec3(1, 0, 0)).x() > .99);
        }
    }
}
