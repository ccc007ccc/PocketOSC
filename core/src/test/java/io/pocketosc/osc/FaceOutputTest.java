package io.pocketosc.osc;

import io.pocketosc.core.FaceFrame;
import io.pocketosc.solve.FaceSolver;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class FaceOutputTest {
    private final AtomicReference<String> error = new AtomicReference<>();
    private DatagramSocket receiver;
    private FaceOutput output;

    @Before public void open() throws Exception {
        receiver = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        receiver.setSoTimeout(2000);
    }

    @After public void close() {
        if (output != null) output.close();
        receiver.close();
        assertNull(error.get());
    }

    private void start(boolean face, boolean hands, boolean upper) {
        output = new FaceOutput("127.0.0.1", receiver.getLocalPort(), new FaceOutput.Options(false, face, hands, upper), error::set);
    }

    private static FaceFrame sample() {
        Map<String, Float> data = new LinkedHashMap<>();
        data.put(FaceSolver.BLINK, .42f);
        data.put(FaceSolver.PITCH, -12f);
        data.put(FaceSolver.YAW, 21f);
        data.put("v2/EyeLidLeft", .25f);
        data.put("v2/JawOpen", .35f);
        data.put("PocketOSC/Hand/Right/Grip", .95f);
        data.put("PocketOSC/Upper/Turn", -.5f);
        return new FaceFrame(15, data);
    }

    private static void string(ByteBuffer data, String expected) {
        byte[] bytes = new byte[expected.length()];
        data.get(bytes);
        assertEquals(expected, new String(bytes, StandardCharsets.US_ASCII));
        do assertEquals(0, data.get()); while (data.position() % 4 != 0);
    }

    private void receive(String address, float... values) throws Exception {
        DatagramPacket packet = new DatagramPacket(new byte[256], 256);
        receiver.receive(packet);
        ByteBuffer data = ByteBuffer.wrap(packet.getData(), 0, packet.getLength());
        string(data, address);
        string(data, values.length == 2 ? ",ff" : ",f");
        for (float number : values) assertEquals(number, data.getFloat(), 0);
        assertFalse(data.hasRemaining());
    }

    private void noPacket() throws Exception {
        receiver.setSoTimeout(80);
        assertThrows(SocketTimeoutException.class, () -> receiver.receive(new DatagramPacket(new byte[256], 256)));
        receiver.setSoTimeout(2000);
    }

    @Test public void nativeEyesWorkWithAllAvatarGroupsOff() throws Exception {
        start(false, false, false);
        output.submit(sample(), 0);
        receive("/tracking/eye/EyesClosedAmount", .42f);
        receive("/tracking/eye/CenterPitchYaw", -12, 21);
        noPacket();
    }

    @Test public void exactAvatarAddressesAndArgumentTypes() throws Exception {
        start(true, true, true);
        output.submit(sample(), 0);
        receive("/tracking/eye/EyesClosedAmount", .42f);
        receive("/tracking/eye/CenterPitchYaw", -12, 21);
        receive("/avatar/parameters/v2/EyeLidLeft", .25f);
        receive("/avatar/parameters/v2/JawOpen", .35f);
        receive("/avatar/parameters/PocketOSC/Hand/Right/Grip", .95f);
        receive("/avatar/parameters/PocketOSC/Upper/Turn", -.5f);
    }

    @Test public void staleFramesAndUnselectedPartsStaySilent() throws Exception {
        start(false, true, false);
        output.submit(sample(), System.nanoTime() - 1);
        noPacket();
        output.submit(new FaceFrame(10, Map.of("PocketOSC/Upper/Lean", .4f,
                "PocketOSC/Hand/Right/Thumb", .5f, "v2/JawOpen", 1f)), 0);
        receive("/avatar/parameters/PocketOSC/Hand/Right/Thumb", .5f);
        noPacket();
    }

    @Test public void resetOnLossAndOnStopDoesNotDriveUnseenChannels() throws Exception {
        start(true, true, true);
        var eyes = new FaceFrame(1, Map.of("v2/EyeLidLeft", 0f));
        output.submit(eyes, 0);
        receive("/avatar/parameters/v2/EyeLidLeft", 0f);
        output.submit(FaceFrame.EMPTY, 0);
        receive("/avatar/parameters/v2/EyeLidLeft", .75f);
        noPacket();
        output.submit(eyes, 0);
        receive("/avatar/parameters/v2/EyeLidLeft", 0f);
        output.close();
        output.submit(eyes, 0);
        receive("/avatar/parameters/v2/EyeLidLeft", .75f);
        noPacket();
    }

    private void flags(boolean active) throws Exception {
        for (String key : new String[]{"EyeTrackingActive", "ExpressionTrackingActive", "LipTrackingActive"}) {
            DatagramPacket packet = new DatagramPacket(new byte[128], 128);
            receiver.receive(packet);
            ByteBuffer data = ByteBuffer.wrap(packet.getData(), 0, packet.getLength());
            string(data, "/avatar/parameters/" + key);
            string(data, active ? ",T" : ",F");
            assertFalse(data.hasRemaining());
        }
    }

    private void nativeFrame(int jaw) throws Exception {
        var packet = new DatagramPacket(new byte[256], 256);
        receiver.receive(packet);
        assertEquals(132, packet.getLength());
        ByteBuffer data = ByteBuffer.wrap(packet.getData(), 0, packet.getLength());
        string(data, "/tracking/face/v1");
        string(data, ",b");
        assertEquals(102, data.getInt());
        for (int index = 0; index < 104; index++) assertEquals(index == 36 ? jaw : 0, data.get() & 255);
        assertFalse(data.hasRemaining());
    }

    @Test public void nativeOnlyNoAvatarFloatsAndOneNeutralBlobOnLossOrStop() throws Exception {
        output = new FaceOutput("127.0.0.1", receiver.getLocalPort(),
                new FaceOutput.Options(true, false, false, false), error::set);
        var face = new FaceFrame(1, Map.of("v2/EyeLid", .75f, "v2/JawOpen", 1f));
        output.submit(face, 0);
        nativeFrame(255);
        output.submit(FaceFrame.EMPTY, 0);
        nativeFrame(0);
        noPacket();
        output.submit(face, 0);
        nativeFrame(255);
        output.close();
        nativeFrame(0);
        noPacket();
    }

    @Test public void defaultOutputsKeepHandsAndBodyIndependentOfLegacyExpressions() throws Exception {
        output = new FaceOutput("127.0.0.1", receiver.getLocalPort(),
                new FaceOutput.Options(true, false, true, true), error::set);
        var fields = new LinkedHashMap<>(sample().values());
        fields.put("v2/EyeLid", .75f);
        output.submit(new FaceFrame(15, fields), 0);
        receive("/tracking/eye/EyesClosedAmount", .42f);
        receive("/tracking/eye/CenterPitchYaw", -12, 21);
        receive("/avatar/parameters/PocketOSC/Hand/Right/Grip", .95f);
        receive("/avatar/parameters/PocketOSC/Upper/Turn", -.5f);
        nativeFrame(Math.round(.35f * 255));
        noPacket();
    }

    @Test public void refreshLegacySwitchesAfterAvatarChangeDuringContinuousMotion() throws Exception {
        start(true, false, false);
        var face = new FaceFrame(1, Map.of("v2/EyeLid", .75f, "v2/JawOpen", .35f));
        long since = System.nanoTime();
        int seen = 0;
        receiver.setSoTimeout(45);
        while (System.nanoTime() - since < 1_600_000_000L && seen < 2) {
            output.submit(face, 0);
            while (true) {
                DatagramPacket packet = new DatagramPacket(new byte[128], 128);
                try { receiver.receive(packet); } catch (SocketTimeoutException nextFrame) { break; }
                String path = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.US_ASCII);
                if (path.startsWith("/avatar/parameters/EyeTrackingActive")) {
                    assertEquals('T', packet.getData()[packet.getLength() - 3]);
                    if (++seen == 2) assertTrue(System.nanoTime() - since >= 950_000_000L);
                }
            }
        }
        assertEquals(2, seen);
    }

    @Test public void activityFlagsUseOscBooleansAndClearOnLoss() throws Exception {
        start(true, false, false);
        Map<String, Float> data = new LinkedHashMap<>();
        data.put("v2/EyeLid", .7f);
        data.put("v2/JawOpen", .2f);
        output.submit(new FaceFrame(1, data), 0);
        receive("/avatar/parameters/v2/EyeLid", .7f);
        receive("/avatar/parameters/v2/JawOpen", .2f);
        flags(true);
        output.submit(new FaceFrame(1, data), 0);
        flags(false);
        for (int i = 0; i < 2; i++) receiver.receive(new DatagramPacket(new byte[128], 128));
        noPacket();
        output.submit(new FaceFrame(1, data), 0);
        receive("/avatar/parameters/v2/EyeLid", .7f);
        receive("/avatar/parameters/v2/JawOpen", .2f);
        flags(true);
        output.close();
        flags(false);
    }

    @Test public void suppressesDuplicatePacketsButImmediatelySendsChanges() throws Exception {
        start(false, false, false);
        output.submit(sample(), 0);
        receive("/tracking/eye/EyesClosedAmount", .42f);
        receive("/tracking/eye/CenterPitchYaw", -12, 21);
        output.submit(sample(), 0);
        noPacket();
        output.submit(new FaceFrame(1, Map.of(FaceSolver.PITCH, -12f, FaceSolver.YAW, 24f)), 0);
        receive("/tracking/eye/CenterPitchYaw", -12, 24);
    }

    @Test public void rejectInvalidTargetsBeforeCreatingAWorker() {
        assertThrows(IllegalArgumentException.class, () -> new FaceOutput("localhost", 9000,
                new FaceOutput.Options(true, false, false, false), error::set));
        assertThrows(IllegalArgumentException.class, () -> new FaceOutput("127.0.0.1", 0,
                new FaceOutput.Options(true, false, false, false), error::set));
    }
}
