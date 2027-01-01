package io.pocketosc.solve;

import io.pocketosc.core.FaceFrame;
import org.junit.Test;
import java.util.LinkedHashMap;
import java.util.Map;
import static org.junit.Assert.*;

public class FaceCalibrationTest {
    private final FaceCalibration service = new FaceCalibration();
    private static final long MS = 1_000_000L;
    private static FaceFrame face() {
        return new FaceFrame(15, Map.ofEntries(
                Map.entry(FaceSolver.PITCH, -6.25f), Map.entry(FaceSolver.YAW, -7f),
                Map.entry("v2/EyeLidLeft", .69f), Map.entry("v2/EyeLidRight", .70f),
                Map.entry("v2/Head/Yaw", -.15f), Map.entry("v2/Head/Pitch", .10f),
                Map.entry("v2/Head/Roll", -.12f), Map.entry("v2/EyeY", .25f),
                Map.entry("v2/EyeX", -.2f), Map.entry("v2/JawOpen", .1f),
                Map.entry(FaceSolver.BLINK, .1f), Map.entry("PocketOSC/Hand/Left/Grip", .55f),
                Map.entry("PocketOSC/Upper/Lean", .22f)));
    }

    private static FaceFrame change(String name, float value) {
        var data = new LinkedHashMap<>(face().values());
        data.put(name, value);
        return new FaceFrame(15, data);
    }

    private FaceFrame calibrate() {
        service.start(0);
        FaceFrame result = null;
        for (int i = 0; i < 6; i++) result = service.apply(face(), (1000 + i * 65) * MS);
        assertEquals(FaceCalibration.State.READY, service.state());
        assertEquals(100, service.progress());
        return result;
    }

    @Test public void protrusionBlocksNeutralAndSmallOffsetsAreNotLearned() {
        service.start(0);
        for (int i = 0; i < 6; i++) service.apply(change("v2/TongueOut", .7f), (1000 + i * 65) * MS);
        assertEquals(0, service.progress());
        for (int i = 0; i < 6; i++) service.apply(change("v2/TongueOut", .04f), (1500 + i * 65) * MS);
        assertEquals(FaceCalibration.State.READY, service.state());
        assertEquals(.6f, service.apply(change("v2/TongueOut", .6f), 2150 * MS).value("v2/TongueOut"), 0);
    }

    @Test public void recenterWithoutChangingBodyOrReconstructingMissingParts() {
        var first = face();
        assertSame(first, service.apply(first, 0));
        var result = calibrate();
        assertEquals(15, result.visible());
        for (var key : first.values().keySet()) {
            assertEquals(key, key.startsWith("PocketOSC") ? first.value(key) : FaceFrame.neutral(key), result.value(key), .00001f);
        }
        assertSame(FaceFrame.EMPTY, service.apply(FaceFrame.EMPTY, 2000 * MS));
        assertEquals(0, service.apply(first, 3000 * MS).value(FaceSolver.YAW), 0);
        service.clear();
        assertSame(first, service.apply(first, 3100 * MS));
        assertEquals(FaceCalibration.State.OFF, service.state());
    }

    @Test public void blinkSpeechAndWidenStillReachTheirExtremesAndGazeIsClamped() {
        calibrate();
        for (String key : new String[]{FaceSolver.BLINK, "v2/EyeLidLeft", "v2/JawOpen"}) {
            for (float value : new float[]{0f, 1f}) {
                assertEquals(value, service.apply(change(key, value), 2_000 * MS).value(key), .00001f);
            }
        }
        assertEquals(35f, service.apply(change(FaceSolver.YAW, 34), 2100 * MS).value(FaceSolver.YAW), 0);
        assertEquals(-10f, service.apply(change(FaceSolver.YAW, -17), 2200 * MS).value(FaceSolver.YAW), 0);
    }

    @Test public void staleFramesDuplicatesBlinksMovementAndGapsBreakOrDelaySampling() {
        service.start(0);
        service.apply(face(), -200 * MS);
        service.apply(face(), 750 * MS);
        assertEquals(0, service.progress());
        for (int i = 0; i < 10; i++) service.apply(face(), (1000 + i) * MS);
        assertEquals(16, service.progress());
        service.apply(change(FaceSolver.BLINK, .5f), 1100 * MS);
        assertEquals(0, service.progress());
        service.apply(face(), 1200 * MS);
        service.apply(face(), 1300 * MS);
        assertEquals(33, service.progress());
        service.apply(change("v2/Head/Yaw", .13f), 1400 * MS);
        assertEquals(16, service.progress());
        service.apply(FaceFrame.EMPTY, 1500 * MS);
        assertEquals(0, service.progress());
        service.apply(face(), 1600 * MS);
        service.apply(face(), 2000 * MS);
        assertEquals(16, service.progress());
        service.apply(change("v2/JawOpen", .6f), 2110 * MS);
        assertEquals(0, service.progress());
        service.apply(change("v2/EyeX", Float.NaN), 2220 * MS);
        assertEquals(0, service.progress());
        service.apply(face(), 5000 * MS);
        assertEquals(FaceCalibration.State.RETRY, service.state());
        calibrate();
    }

    @Test public void averagesSixFramesInsteadOfUsingLastObservation() {
        service.start(0);
        for (int i = 0; i < 6; i++)
            service.apply(change("v2/Head/Roll", i % 2 == 0 ? .16f : .18f), (850 + i * 60) * MS);
        assertEquals(0, service.apply(change("v2/Head/Roll", .17f), 1450 * MS).value("v2/Head/Roll"), 1e-6);
    }
}
