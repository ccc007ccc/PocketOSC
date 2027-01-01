package io.pocketosc.osc;

import io.pocketosc.core.FaceFrame;
import io.pocketosc.core.Observation;
import io.pocketosc.core.Vec3;
import io.pocketosc.solve.FaceSolver;
import io.pocketosc.solve.PoseSolver;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class FaceTrackingV1Test {
    private final FaceTrackingV1 packet = new FaceTrackingV1();

    private static FaceFrame solve(Map<String, Float> values) {
        var data = new HashMap<>(values);
        data.putIfAbsent("jawOpen", 0f);
        data.putIfAbsent("eyeBlinkLeft", 0f);
        Vec3[] points = new Vec3[478];
        Arrays.fill(points, Vec3.ZERO);
        return new FaceSolver().solve(new Observation(1L, 480, 640, 650, Map.of()),
                data, points, new Vec3[0], new Vec3[0], PoseSolver.Smoothing.STABLE);
    }

    @Test public void officialJawExampleHasExactlyOneBlobWithOnlyByte36Set() {
        byte[] reply = packet.encode(solve(Map.of("jawOpen", 1f)));
        var expected = ByteBuffer.allocate(132);
        expected.put("/tracking/face/v1".getBytes(StandardCharsets.US_ASCII));
        expected.position(20);
        expected.put(new byte[]{',', 'b', 0, 0, 0, 0, 0, 102});
        expected.put(28 + 36, (byte) 255);
        assertArrayEquals(expected.array(), reply);
    }

    @Test public void tongueChannelsUseOfficialIndicesAndClearBetweenPackets() {
        for (int sign : new int[]{-1, 1}) {
            var values = Map.of("v2/TongueOut", 1f, "v2/TongueY", sign * .5f, "v2/TongueX", -sign * .4f);
            byte[] bytes = packet.encode(new FaceFrame(FaceFrame.FACE, values));
            byte[] expected = new byte[104];
            expected[86] = (byte) 255;
            expected[sign > 0 ? 87 : 88] = (byte) 128;
            expected[sign > 0 ? 90 : 89] = 102;
            assertArrayEquals(expected, Arrays.copyOfRange(bytes, 28, 132));
            packet.encode(solve(Map.of("jawOpen", 1f)));
            assertArrayEquals(new byte[18], Arrays.copyOfRange(bytes, 28 + 86, 132));
        }
    }

    @Test public void gazeAndJawUseSeparateSignedDirectionsAndPlayerSides() {
        var face = solve(Map.of("eyeLookInLeft", .5f, "eyeLookOutRight", .4f,
                "eyeLookUpLeft", 1f, "eyeLookDownRight", .6f, "eyeBlinkRight", .25f,
                "jawLeft", .7f, "mouthRight", 1f, "mouthSmileLeft", .8f, "mouthFrownRight", .3f));
        byte[] data = packet.encode(face);
        byte[] expected = new byte[102];
        expected[0] = 102;
        expected[3] = (byte) 153;
        expected[5] = (byte) 128;
        expected[6] = (byte) 255;
        expected[8] = 64;
        expected[38] = (byte) 179;
        expected[66] = expected[68] = (byte) 255;
        expected[71] = (byte) 204;
        expected[74] = 77;
        assertArrayEquals(expected, Arrays.copyOfRange(data, 28, 130));
    }

    @Test public void allMediaPipeGroupsAndUnsupportedGapsFollowTheNativeOrder() {
        var mappings = Map.ofEntries(
                Map.entry("eyeLookInRight", "1"), Map.entry("eyeLookOutLeft", "4"),
                Map.entry("eyeLookUpRight", "2"), Map.entry("eyeLookDownLeft", "7"),
                Map.entry("eyeBlinkLeft", "9"), Map.entry("eyeSquintRight", "14"), Map.entry("eyeWideLeft", "17"),
                Map.entry("browDownRight", "20"), Map.entry("browInnerUp", "22 23"), Map.entry("browOuterUpLeft", "25"),
                Map.entry("cheekSquintLeft", "31"), Map.entry("cheekPuff", "32 33"),
                Map.entry("jawRight", "37"), Map.entry("jawForward", "39"), Map.entry("mouthClose", "43"),
                Map.entry("mouthRollUpper", "44 45"), Map.entry("mouthRollLower", "46 47"),
                Map.entry("mouthFunnel", "50 51 52 53"), Map.entry("mouthPucker", "54 55 56 57"),
                Map.entry("mouthUpperUpRight", "58"), Map.entry("noseSneerLeft", "63"),
                Map.entry("mouthLowerDownLeft", "65"), Map.entry("mouthLeft", "67 69"),
                Map.entry("mouthSmileRight", "70"), Map.entry("mouthFrownLeft", "75"),
                Map.entry("mouthStretchRight", "76"), Map.entry("mouthDimpleLeft", "79"),
                Map.entry("mouthShrugUpper", "80"), Map.entry("mouthShrugLower", "81"),
                Map.entry("mouthPressLeft", "83"));
        mappings.forEach((name, slots) -> {
            byte[] data = packet.encode(solve(Map.of(name, 1f)));
            byte[] expected = new byte[104];
            for (String slot : slots.split(" ")) expected[Integer.parseInt(slot)] = (byte) 255;
            assertArrayEquals(name, expected, Arrays.copyOfRange(data, 28, 132));
        });
    }

    @Test public void nonfiniteValuesAndLostFaceNeverLeakTheLastExpression() {
        packet.encode(solve(Map.of("jawOpen", 1f, "eyeBlinkLeft", 1f)));
        var empty = packet.encode(FaceFrame.EMPTY);
        assertArrayEquals(new byte[104], Arrays.copyOfRange(empty, 28, 132));
        var data = packet.encode(new FaceFrame(1, Map.of("v2/JawOpen", Float.NaN, "v2/EyeWideLeft", -1f,
                "v2/LipPucker", Float.POSITIVE_INFINITY, "v2/MouthPressRight", 3f)));
        byte[] expected = new byte[104];
        expected[82] = (byte) 255;
        assertArrayEquals(expected, Arrays.copyOfRange(data, 28, 132));
    }
}
