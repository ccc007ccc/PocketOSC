package io.pocketosc;

import io.pocketosc.chat.Chatbox;
import io.pocketosc.network.OscTarget;

import static io.pocketosc.core.Joint.*;
import static org.junit.Assert.*;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;
import io.pocketosc.core.Joint;
import io.pocketosc.core.Landmark;
import io.pocketosc.core.Observation;
import io.pocketosc.core.Vec3;
import io.pocketosc.TrackingSession.Settings;

public class TrackingSessionTest {
    private static Observation stance(int index) {
        var marks = new EnumMap<Joint, Landmark>(Joint.class);
        Joint[] left = {LEFT_SHOULDER, LEFT_HIP, LEFT_KNEE, LEFT_ANKLE, LEFT_TOE, LEFT_HEEL};
        Joint[] right = {RIGHT_SHOULDER, RIGHT_HIP, RIGHT_KNEE, RIGHT_ANKLE, RIGHT_TOE, RIGHT_HEEL};
        double[] y = {-0.5, 0, 0.45, 0.9, 0.98, 0.98};
        for (int i = 0; i < y.length; i++) {
            double z = i == 4 ? -0.16 : 0;
            for (int sign : new int[]{1, -1}) {
                Vec3 p = new Vec3(sign * 0.16, y[i], z);
                marks.put(sign == 1 ? left[i] : right[i], new Landmark(
                        0.5 + p.x() / (3 + z), 0.5 + p.y() / (3 + z), p, 1));
            }
        }
        return new Observation(index * 50_000_000L, 720, 720, 720, marks);
    }

    @Test public void localSettingsAndValidation() {
        assertTrue(new Settings(170, " ", 9000).local());
        assertThrows(IllegalArgumentException.class, () -> new Settings(5, "", 9000));
        assertThrows(IllegalArgumentException.class, () -> new Settings(170, "", 65536));
        assertThrows(IllegalArgumentException.class, () -> new Settings(170, "255.255.255.255", 9000));
        try (var local = new TrackingSession(new Settings(175, "", 9000), e -> fail(e))) {
            for (int i = 0; i < 20; i++) assertFalse(local.process(stance(i)).calibrated());
            assertNotNull(local.process(stance(20)).trackers());
        }
    }

    @Test public void expiredImagesCannotFinishCalibrationOrPublishAPose() {
        try (var local = new TrackingSession(new Settings(175, "", 9000), e -> fail(e))) {
            for (int i = 0; i < 20; i++) local.process(stance(i));
            var expired = local.process(stance(20), System.nanoTime() - 1);
            assertFalse(expired.calibrated());
            assertEquals(0, expired.progress(), 0);
            for (int i = 21; i < 41; i++) assertNull(local.process(stance(i)).trackers());
            assertNotNull(local.process(stance(41)).trackers());
            assertNull(local.process(stance(42), System.nanoTime() - 1).trackers());
            assertNotNull(local.process(stance(43)).trackers());
        }
    }

    @Test public void skippedInferenceResetsOnlyAnUnfinishedStandingAttempt() {
        try (var local = new TrackingSession(new Settings(175, "", 9000), e -> fail(e))) {
            for (int i = 0; i < 20; i++) local.process(stance(i));
            long deadline = System.nanoTime();
            var dropped = FrameAnalyzer.Frame.dropped(null, local, deadline);
            assertEquals(deadline, dropped.deadline());
            assertNull(dropped.pose());
            assertNull(dropped.result().trackers());
            assertEquals(0, dropped.result().progress(), 0);
            for (int i = 21; i < 41; i++) assertNull(local.process(stance(i)).trackers());
            assertNotNull(local.process(stance(41)).trackers());
            assertTrue(local.expired().calibrated());
            assertNotNull(local.process(stance(43)).trackers());
        }
    }

    @Test public void partialFramesStillTrackWithoutInflatingTheWaistAndFeetRate() {
        try (var local = new TrackingSession(new Settings(175, "", 9000), e -> fail(e))) {
            for (int i = 0; i < 20; i++) local.process(stance(i));
            assertTrue(local.process(stance(20)).completeLowerBody());
            Observation pose = stance(21);
            var cropped = new EnumMap<>(pose.joints());
            cropped.remove(LEFT_ANKLE);
            var partial = local.process(new Observation(pose.timestampNanos(), 720, 720, 720, cropped));
            assertNotNull(partial.trackers().waist());
            assertFalse(partial.completeLowerBody());
        }
    }

    @Test public void chatAndBodyUseOneOscDestination() throws Exception {
        try (var socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
            var target = new OscTarget("127.0.0.1", socket.getLocalPort());
            socket.setSoTimeout(2000);
            var packet = new DatagramPacket(new byte[128], 128);
            try (var tracking = new TrackingSession(target.tracking(175, 3), e -> fail(e))) {
                Chatbox.INSTANCE.send(target.getEndpoint(), "Quest 3", false, false);
                socket.receive(packet);
                assertTrue(new String(packet.getData(), StandardCharsets.US_ASCII).startsWith("/chatbox/input"));
                for (int i = 0; i <= 20; i++) tracking.process(stance(i));
                packet.setLength(128);
                socket.receive(packet);
                assertTrue(new String(packet.getData(), StandardCharsets.US_ASCII).startsWith("/tracking/trackers/head/"));
            }
        }
    }

    @Test public void calibrationToLoopbackStopsOnLossAndClose() throws Exception {
        var error = new AtomicReference<String>();
        try (var socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
             var session = new TrackingSession(new Settings(180, "127.0.0.1", socket.getLocalPort()), error::set)) {
            var packet = new DatagramPacket(new byte[128], 128);
            for (int i = 0; i < 20; i++) assertNull(session.process(stance(i)).trackers());
            socket.setSoTimeout(120);
            assertThrows(SocketTimeoutException.class, () -> socket.receive(packet));
            socket.setSoTimeout(2000);
            for (int i = 20; i <= 21; i++) {
                assertNotNull(session.process(stance(i)).trackers());
                for (int id = i == 20 ? 0 : 1; id <= 5; id++) {
                    for (String type : new String[]{"position", "rotation"}) {
                        packet.setLength(128);
                        socket.receive(packet);
                        String path = "/tracking/trackers/" + (id == 0 ? "head" : id) + "/" + type;
                        assertEquals(path, new String(packet.getData(), 0, path.length(), StandardCharsets.US_ASCII));
                    }
                }
            }
            assertNull(session.process(new Observation(1_100_000_000L, 720, 720, 720, java.util.Map.of())).trackers());
            session.close();
            assertNull(session.process(stance(23)));
            socket.setSoTimeout(120);
            assertThrows(SocketTimeoutException.class, () -> socket.receive(packet));
            assertNull(error.get());
        }
    }

    @Test public void selectedOnlyAndMissingOnlyFramesKeepCalibration() {
        var target = new OscTarget("", 9000);
        var knee = new io.pocketosc.core.TrackerSelection(16);
        try (var sparse = new TrackingSession(target.tracking(175, knee), e -> fail(e))) {
            for (int i = 0; i < 20; i++) sparse.process(stance(i));
            assertEquals(16, sparse.process(stance(20)).trackers().mask());
            var missing = stance(21);
            var joints = new EnumMap<>(missing.joints());
            joints.remove(RIGHT_KNEE);
            var result = sparse.process(new Observation(missing.timestampNanos(), 720, 720, 720, joints));
            assertTrue(result.calibrated());
            assertNull(result.trackers());
            assertEquals(16, sparse.process(stance(22)).trackers().mask());
        }
        assertEquals(1, target.tracking(175, 1).selection().mask());
    }
}
