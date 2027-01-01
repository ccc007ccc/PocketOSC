package io.pocketosc.osc;

import io.pocketosc.core.FaceFrame;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** VRChat's OSC Face Tracking v1. See https://creators.vrchat.com/avatars/face-tracking/osc */
final class FaceTrackingV1 {
    static final int KEYS = 102;
    private static final int DATA = 28; // padded address (20), type tags (4), blob length (4)
    private final byte[] bytes = new byte[DATA + KEYS + 2];

    FaceTrackingV1() {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        buffer.put("/tracking/face/v1".getBytes(StandardCharsets.US_ASCII));
        buffer.position(20);
        buffer.put((byte) ',').put((byte) 'b');
        buffer.putInt(24, KEYS);
    }

    private void put(int index, float value) {
        if (Float.isFinite(value) && value > 0)
            bytes[DATA + index] = (byte) Math.round(255f * Math.min(1f, value));
    }

    /** Reused on the UDP worker only. Keep unobserved keys and the two padding bytes zero. */
    byte[] encode(FaceFrame face) {
        Arrays.fill(bytes, DATA, bytes.length, (byte) 0);
        if (!face.detected(FaceFrame.FACE)) return bytes;
        for (int s = 0; s <= 1; s++) {
            String side = s == 0 ? "Right" : "Left";
            // VRCFT gaze is signed from the user's perspective. Native keys separate out/in/up/down.
            float out = (s == 0 ? 1 : -1) * face.value("v2/Eye" + side + "X");
            float up = face.value("v2/Eye" + side + "Y");
            put(4 * s, out);
            put(4 * s + 1, -out);
            put(4 * s + 2, up);
            put(4 * s + 3, -up);
            put(8 + s, face.value("v2/EyeClosed" + side));
            put(14 + s, face.value("v2/EyeSquint" + side));
            put(16 + s, face.value("v2/EyeWide" + side));
            put(20 + s, face.value("v2/BrowLowerer" + side));
            put(22 + s, face.value("v2/BrowInnerUp" + side));
            put(24 + s, face.value("v2/BrowOuterUp" + side));
            put(30 + s, face.value("v2/CheekSquint" + side));
            put(32 + s, face.value("v2/CheekPuffSuck"));
            put(44 + s, face.value("v2/LipSuckUpper"));
            put(46 + s, face.value("v2/LipSuckLower"));
            put(50 + s, face.value("v2/LipFunnel"));
            put(52 + s, face.value("v2/LipFunnel"));
            put(54 + s, face.value("v2/LipPucker"));
            put(56 + s, face.value("v2/LipPucker"));
            put(58 + s, face.value("v2/MouthUpperUp" + side));
            put(62 + s, face.value("v2/NoseSneer" + side));
            put(64 + s, face.value("v2/MouthLowerDown" + side));
            float mouth = (s == 0 ? 1 : -1) * face.value("v2/MouthX");
            put(66 + s, mouth);
            put(68 + s, mouth);
            put(70 + s, face.value("v2/MouthCornerPull" + side));
            put(74 + s, face.value("v2/MouthFrown" + side));
            put(76 + s, face.value("v2/MouthStretch" + side));
            put(78 + s, face.value("v2/MouthDimple" + side));
            put(82 + s, face.value("v2/MouthPress" + side));
        }
        put(36, face.value("v2/JawOpen"));
        put(37, face.value("v2/JawX"));
        put(38, -face.value("v2/JawX"));
        put(39, face.value("v2/JawZ"));
        put(43, face.value("v2/MouthClosed"));
        put(80, face.value("v2/MouthRaiserUpper"));
        put(81, face.value("v2/MouthRaiserLower"));
        put(86, face.value("v2/TongueOut"));
        put(87, face.value("v2/TongueY"));
        put(88, -face.value("v2/TongueY"));
        put(89, face.value("v2/TongueX"));
        put(90, -face.value("v2/TongueX"));
        return bytes;
    }
}
