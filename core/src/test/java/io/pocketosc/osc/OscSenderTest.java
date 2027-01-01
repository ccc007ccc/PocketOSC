package io.pocketosc.osc;

import io.pocketosc.core.Quat;
import io.pocketosc.core.Tracker;
import io.pocketosc.core.TrackingFrame;
import io.pocketosc.core.Vec3;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class OscSenderTest {
    private static final String LOOPBACK = "127.0.0.1";
    private DatagramSocket receiver;
    private OscSender sender;

    @Before public void open() throws IOException {
        receiver = new DatagramSocket(0, InetAddress.getByName(LOOPBACK));
        receiver.setSoTimeout(1500);
        sender = new OscSender(LOOPBACK, receiver.getLocalPort());
    }

    @After public void close() {
        if (sender != null) sender.close();
        if (receiver != null) receiver.close();
    }

    @Test public void sendsSixPaddedBigEndianMessagesAndOnlyAlignsWhenRequested() throws IOException {
        Tracker waist = new Tracker(new Vec3(0, 1.25, -2), new Quat(0, 0, 0, 1));
        Tracker left = new Tracker(new Vec3(-0.25, 0.125, 0.5), unityRotation(15, -25, 65));
        Tracker right = new Tracker(new Vec3(0.75, 0.125, 0.25), unityRotation(-20, 30, -40));
        sender.align(new Vec3(0, 1.75, -2), -45);
        sender.send(new TrackingFrame(1, waist, left, right));

        expect("head/position", 0, 1.75, -2);
        expect("head/rotation", 0, -45, 0);
        expect("1/position", 0, 1.25, -2);
        expect("1/rotation", 0, 0, 0);
        expect("2/position", -0.25, 0.125, 0.5);
        expect("2/rotation", 15, -25, 65);
        expect("3/position", 0.75, 0.125, 0.25);
        expect("3/rotation", -20, 30, -40);
        expectNoPacket();
    }

    @Test public void missingFeetNeverRepeatStalePacketsOrRenumberTheOtherSide() throws IOException {
        Tracker t = new Tracker(new Vec3(0, 1, 0), Quat.IDENTITY);
        for (int mask = 0; mask < 4; mask++) {
            sender.send(new TrackingFrame(mask, t, (mask & 1) != 0 ? t : null, (mask & 2) != 0 ? t : null));
            for (int id = 1; id <= 3; id++) {
                if (id == 1 || (mask & (id - 1)) != 0) {
                    expect(id + "/position", 0, 1, 0);
                    expect(id + "/rotation", 0, 0, 0);
                }
            }
            expectNoPacket();
        }
    }

    @Test public void isolatedKneeAndChestKeepTheirIdsAndValidateBeforeAnyPacket() throws IOException {
        Tracker t = new Tracker(new Vec3(0, 1, 0), Quat.IDENTITY);
        Tracker bad = new Tracker(new Vec3(Double.NaN, 0, 0), Quat.IDENTITY);
        assertThrows(IllegalArgumentException.class, () -> sender.send(new TrackingFrame(1, t, t, t, t, t, bad)));
        expectNoPacket();
        sender.send(new TrackingFrame(2, t, null, t, null, t, t));
        for (int id : new int[]{1, 3, 5, 6}) {
            expect(id + "/position", 0, 1, 0);
            expect(id + "/rotation", 0, 0, 0);
        }
        expectNoPacket();
    }

    @Test public void preservesOrientationAtBothPitchPolesAndNearby() throws IOException {
        Vec3 origin = new Vec3(0, 0, 0);
        sender.send(new TrackingFrame(2,
                new Tracker(origin, unityRotation(90, 60, 30)),
                new Tracker(origin, unityRotation(-90, 60, 30)),
                new Tracker(origin, unityRotation(89.999, 60, 30))));
        expect("1/position", 0, 0, 0);
        expect("1/rotation", 90, 30, 0);
        expect("2/position", 0, 0, 0);
        expect("2/rotation", -90, 90, 0);
        expect("3/position", 0, 0, 0);
        expect("3/rotation", 89.999, 60, 30);
    }

    @Test public void invalidDataNeverSendsAPartialFrame() throws IOException {
        Vec3 origin = new Vec3(0, 0, 0);
        Quat identity = new Quat(0, 0, 0, 1);
        Tracker valid = new Tracker(origin, identity);
        assertThrows(IllegalArgumentException.class, () -> sender.align(origin, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> sender.align(origin, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> sender.send(new TrackingFrame(1, valid, valid,
                new Tracker(new Vec3(0, 0, Double.MAX_VALUE), identity))));
        assertThrows(IllegalArgumentException.class, () -> sender.send(new TrackingFrame(2, valid, valid,
                new Tracker(origin, new Quat(0, 0, 0, 0)))));
        expectNoPacket();
    }

    @Test public void rejectsHostnamesAmbiguousAddressesAndNonUnicastDestinations() {
        String[] invalid = {null, "", "localhost", "::1", "127.1", "127.0.0.1.", "127.0.0.-1",
                "127.00.0.1", "192.168.1.256", "0.0.0.0", "0.1.2.3", "224.0.0.1", "255.255.255.255"};
        for (String address : invalid) {
            assertThrows(address, IllegalArgumentException.class, () -> new OscSender(address, 9000));
        }
        assertThrows(IllegalArgumentException.class, () -> new OscSender(LOOPBACK, 0));
        assertThrows(IllegalArgumentException.class, () -> new OscSender(LOOPBACK, 65536));
    }

    @Test public void closedSenderFailsClearly() {
        sender.close();
        assertThrows(IOException.class, () -> sender.align(new Vec3(0, 1, 0), 0));
    }

    private void expect(String path, double x, double y, double z) throws IOException {
        DatagramPacket datagram = new DatagramPacket(new byte[256], 256);
        receiver.receive(datagram);
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(
                datagram.getData(), datagram.getOffset(), datagram.getLength()));
        expectString(input, "/tracking/trackers/" + path);
        expectString(input, ",fff");
        assertEquals(x, input.readFloat(), 1e-5);
        assertEquals(y, input.readFloat(), 1e-5);
        assertEquals(z, input.readFloat(), 1e-5);
        assertEquals(-1, input.read());
    }

    private static void expectString(DataInputStream input, String expected) throws IOException {
        for (byte b : expected.getBytes(StandardCharsets.US_ASCII)) assertEquals(b, input.readByte());
        int length = expected.length();
        do {
            assertEquals(0, input.readByte());
        } while (++length % 4 != 0);
    }

    private void expectNoPacket() throws IOException {
        receiver.setSoTimeout(100);
        assertThrows(SocketTimeoutException.class,
                () -> receiver.receive(new DatagramPacket(new byte[256], 256)));
    }

    private static Quat unityRotation(double x, double y, double z) {
        double sx = Math.sin(Math.toRadians(x) / 2), cx = Math.cos(Math.toRadians(x) / 2);
        double sy = Math.sin(Math.toRadians(y) / 2), cy = Math.cos(Math.toRadians(y) / 2);
        double sz = Math.sin(Math.toRadians(z) / 2), cz = Math.cos(Math.toRadians(z) / 2);
        // Hamilton product qY * qX * qZ.
        return new Quat(cy*sx*cz + sy*cx*sz, sy*cx*cz - cy*sx*sz,
                cy*cx*sz - sy*sx*cz, cy*cx*cz + sy*sx*sz);
    }

    @Test public void noSyntheticWaistOrCompactedElbowsInCustomLayouts() throws IOException {
        Tracker t = new Tracker(new Vec3(-.1, 1, .2), Quat.IDENTITY);
        sender.send(new TrackingFrame(1, t, null, null));
        expect("1/position", -.1, 1, .2);
        expect("1/rotation", 0, 0, 0);
        sender.send(new TrackingFrame(2, null, null, t, null, null, null, t, t));
        for (int id : new int[]{3, 7, 8}) {
            expect(id + "/position", -.1, 1, .2);
            expect(id + "/rotation", 0, 0, 0);
        }
        expectNoPacket();
    }
}
