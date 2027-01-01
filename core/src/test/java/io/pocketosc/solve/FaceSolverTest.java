package io.pocketosc.solve;

import io.pocketosc.core.*;
import org.junit.Test;
import java.util.Arrays;
import java.util.Map;
import static org.junit.Assert.*;

public class FaceSolverTest {
    private final FaceSolver solver = new FaceSolver();
    private static final Vec3[] NONE = new Vec3[0];

    private FaceFrame face(int frame, Map<String, Float> expressions) {
        Vec3[] mesh = new Vec3[478];
        Arrays.fill(mesh, Vec3.ZERO);
        mesh[263] = new Vec3(1, 0, 0);
        mesh[152] = new Vec3(0, 1, 0);
        return solver.solve(new Observation(frame * 40_000_000L, 640, 480, 650, Map.of()),
                expressions, mesh, NONE, NONE, PoseSolver.Smoothing.STABLE);
    }

    @Test public void detailedFaceRequiresThePrimaryFaceAndReleasesAfterLoss() {
        Vec3[] points = new Vec3[478];
        Arrays.fill(points, Vec3.ZERO);
        var detail = new FaceDetail(.65, 1, 0, .8, -.3, .4);
        var blends = Map.of("jawOpen", .1f, "eyeBlinkLeft", .45f);
        for (int i = 1; i <= 3; i++) {
            var obs = new Observation(i * 40_000_000L, 640, 480, 650, Map.of());
            var frame = solver.solve(obs, blends, i == 2 ? NONE : points, NONE, NONE,
                    PoseSolver.Smoothing.BALANCED, i == 3 ? FaceDetail.NONE : detail);
            if (i == 1) {
                assertEquals(.65, frame.value("v2/JawOpen"), .001);
                assertEquals(1, frame.value("v2/EyeClosedLeft"), 0);
                assertEquals(.8, frame.value("v2/TongueOut"), .001);
                assertEquals(-.3, frame.value("v2/TongueX"), .001);
                assertEquals(.4, frame.value("v2/TongueY"), .001);
            } else {
                assertEquals(0, frame.value("v2/TongueOut"), 0);
                assertEquals(i == 3, frame.values().containsKey("v2/TongueOut"));
            }
        }
    }

    @Test public void eyeDirectionsAndBlinkAreInTheReceiversCoordinateSystem() {
        var frame = face(1, Map.of("eyeBlinkLeft", 1f, "eyeLookInLeft", .6f, "eyeLookOutRight", .4f,
                "eyeLookUpLeft", .5f, "eyeLookUpRight", .3f, "jawOpen", .37f, "mouthSmileRight", .2f));
        assertEquals(FaceFrame.FACE, frame.visible());
        assertEquals(.5, frame.value(FaceSolver.BLINK), 1e-6);
        assertEquals(17.5, frame.value(FaceSolver.YAW), 1e-5);
        assertEquals(-10, frame.value(FaceSolver.PITCH), 1e-5);
        assertEquals(0, frame.value("v2/EyeLidLeft"), 1e-6);
        assertEquals(.75, frame.value("v2/EyeLidRight"), 1e-6);
        assertEquals(.37, frame.value("v2/JawOpen"), 1e-6);
        assertEquals(.2, frame.value("v2/MouthCornerPullRight"), 1e-6);
        assertEquals(0, frame.value("v2/Head/Yaw"), 1e-6);
        assertEquals(0, frame.value("v2/Head/Pitch"), 1e-6);
        assertEquals(0, frame.value("v2/Head/Roll"), 1e-6);
    }

    private static FaceFrame measured(Vec3 across, Vec3 down, double gap, float jaw, float blink) {
        Vec3[] mesh = new Vec3[478];
        Arrays.fill(mesh, Vec3.ZERO);
        mesh[263] = across;
        mesh[152] = down.scale(1.6);
        mesh[133] = across.scale(.27);
        mesh[362] = across.scale(.73);
        mesh[145] = down.scale(.09);
        mesh[374] = down.scale(.016);
        mesh[14] = down.scale(gap).add(across.scale(.18));
        return new FaceSolver().solve(new Observation(1, 640, 480, 650, Map.of()),
                Map.of("eyeBlinkLeft", blink, "eyeBlinkRight", .05f, "jawOpen", jaw),
                mesh, NONE, NONE, PoseSolver.Smoothing.STABLE);
    }

    @Test public void lipOpeningAndSupportedBlinksSurviveWeakBlendshapesScaleAndHeadRoll() {
        for (int n : new int[]{1, 50, 140}) {
            Vec3 across = new Vec3(.6 * n, .8 * n, 0);
            Vec3 down = new Vec3(-.8 * n, .6 * n, 0);
            var f = measured(across, down, .1975, .002f, .6f);
            assertEquals(.5f, f.value("v2/JawOpen"), 1e-5);
            assertEquals(1f, f.value("v2/EyeClosedLeft"), 1e-5);
            assertEquals(0f, f.value("v2/EyeLidLeft"), 1e-5);
            assertEquals(.525f, f.value(FaceSolver.BLINK), 1e-5);
            var still = measured(across, down, .009, 0, .1f);
            assertEquals(0f, still.value("v2/JawOpen"), 0);
            assertEquals(.1f, still.value("v2/EyeClosedLeft"), 0);
            assertEquals(.8f, measured(across, down, .03, .8f, .1f).value("v2/JawOpen"), 0);
            assertEquals(1f, measured(across, down, .55, 0, 0).value("v2/JawOpen"), 0);
        }
    }

    @Test public void missingAndNonFiniteValuesDoNotLeakIntoTheNextFace() {
        var a = face(1, Map.of("eyeBlinkLeft", 2f, "jawOpen", Float.NaN, "browInnerUp", -2f));
        assertTrue(a.values().values().stream().allMatch(Float::isFinite));
        assertEquals(0, a.value("v2/JawOpen"), 1e-6);
        var b = face(2, Map.of("eyeBlinkLeft", 0f, "jawOpen", 1f));
        assertTrue(b.value("v2/JawOpen") > 0 && b.value("v2/JawOpen") < 1);
        assertEquals(FaceFrame.EMPTY, face(3, Map.of()));
        assertEquals(1, face(4, Map.of("eyeBlinkLeft", 0f, "jawOpen", 1f)).value("v2/JawOpen"), 0);
        assertEquals(0, face(14, Map.of("eyeBlinkLeft", 0f, "jawOpen", 0f)).value("v2/JawOpen"), 0);
    }

    private static Landmark mark(double x, double y, double z) {
        return new Landmark(.5, .5, new Vec3(x, y, z), .99);
    }

    @Test public void oneHandAndArmsCanRemainVisibleWhenTheFaceDisappears() {
        var pose = new Observation(0, 960, 540, 640, Map.of(
                Joint.LEFT_SHOULDER, mark(.2, 0, 0), Joint.RIGHT_SHOULDER, mark(-.2, 0, 0),
                Joint.LEFT_ELBOW, mark(.5, 0, 0), Joint.LEFT_WRIST, mark(.5, -.25, 0)));
        var hand = new Vec3[21];
        hand[0] = Vec3.ZERO;
        for (int i = 1; i < 21; ++i) hand[i] = new Vec3(0, -.04 - ((i - 1) % 4) * .025, 0);
        var frame = solver.solve(pose, Map.of(), NONE, hand, NONE, PoseSolver.Smoothing.BALANCED);
        assertEquals(FaceFrame.UPPER | FaceFrame.LEFT, frame.visible());
        assertEquals(.5, frame.value("PocketOSC/Upper/Left/Raise"), 1e-6);
        assertEquals(.5, frame.value("PocketOSC/Upper/Left/Bend"), 1e-6);
        assertEquals(-.5, frame.value("PocketOSC/Upper/Left/WristX"), 1e-6);
        assertEquals(0, frame.value("PocketOSC/Hand/Left/Grip"), 1e-6);
        assertFalse(frame.values().containsKey("PocketOSC/Hand/Right/Grip"));
        hand[19] = hand[18];
        var lost = solver.solve(pose, Map.of(), NONE, hand, NONE, PoseSolver.Smoothing.STABLE);
        assertEquals(FaceFrame.UPPER, lost.visible());
        assertFalse(lost.values().containsKey("PocketOSC/Hand/Left/Thumb"));
    }
}
