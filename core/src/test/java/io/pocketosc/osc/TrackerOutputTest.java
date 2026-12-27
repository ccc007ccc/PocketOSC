package io.pocketosc.osc;

import io.pocketosc.core.Quat;
import io.pocketosc.core.Tracker;
import io.pocketosc.core.TrackingFrame;
import io.pocketosc.core.Vec3;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class TrackerOutputTest {
    private static final String LOOPBACK = "127.0.0.1";
    private static final Vec3 HEAD = new Vec3(0, 1.75, 0);
    private final BlockingQueue<String> errors = new LinkedBlockingQueue<>();
    private DatagramSocket receiver;
    private TrackerOutput output;

    @Before public void open() throws IOException {
        receiver = new DatagramSocket(0, InetAddress.getByName(LOOPBACK));
        receiver.setSoTimeout(2000);
        output = new TrackerOutput(LOOPBACK, receiver.getLocalPort(), errors::add);
    }

    @After public void close() {
        if (output != null) output.close();
        if (receiver != null) receiver.close();
    }

    @Test public void alignsOnceAndIgnoresOldFramesOrSubmissionsAfterClose() throws IOException {
        output.submit(frame(1), HEAD);
        expect("head/position", 1.75f);
        expect("head/rotation", 0);
        expectTrackers(1);

        output.submit(frame(3), Vec3.ZERO);
        output.submit(frame(2), HEAD);
        expectTrackers(3);
        output.close();
        output.close();
        output.submit(frame(4), HEAD);
        expectSilence();
        assertTrue(errors.isEmpty());
    }

    @Test public void expiredMailboxEntrySendsNoAlignmentAndFreshFrameRecovers() throws IOException {
        output.submit(frame(1), HEAD, System.nanoTime() - 1);
        expectSilence();
        receiver.setSoTimeout(2000);
        output.submit(frame(2), HEAD, System.nanoTime() + 2_000_000_000L);
        expect("head/position", 1.75f);
        expect("head/rotation", 0);
        expectTrackers(2);
    }

    @Test public void immediateCloseCancelsAnIdleWorkerWithoutError() throws IOException {
        output.close();
        output.submit(frame(1), HEAD);
        expectSilence();
        assertTrue(errors.isEmpty());
    }

    @Test public void stopsAndReportsInvalidCalibrationOnce() throws Exception {
        output.submit(frame(1), new Vec3(0, Double.NaN, 0));
        assertNotNull(errors.poll(2, TimeUnit.SECONDS));
        output.submit(frame(2), HEAD);
        expectSilence();
        assertTrue(errors.isEmpty());
    }

    @Test public void rejectsInvalidSettingsBeforeStartingAWorker() {
        assertThrows(IllegalArgumentException.class,
                () -> new TrackerOutput("host.local", 9000, errors::add));
        assertThrows(IllegalArgumentException.class,
                () -> new TrackerOutput(LOOPBACK, -1, errors::add));
    }

    private static TrackingFrame frame(int number) {
        Tracker tracker = new Tracker(new Vec3(0, number, 0), Quat.IDENTITY);
        return new TrackingFrame(number, tracker, tracker, tracker);
    }

    private void expectTrackers(int number) throws IOException {
        for (int i = 1; i <= 3; i++) {
            expect(i + "/position", number);
            expect(i + "/rotation", 0);
        }
    }

    private void expect(String path, float expectedY) throws IOException {
        DatagramPacket packet = new DatagramPacket(new byte[128], 128);
        receiver.receive(packet);
        String address = "/tracking/trackers/" + path;
        assertEquals(address, new String(packet.getData(), 0, address.length(), StandardCharsets.US_ASCII));
        assertEquals(expectedY, ByteBuffer.wrap(packet.getData()).getFloat(packet.getLength() - 8), 0);
    }

    private void expectSilence() throws IOException {
        receiver.setSoTimeout(100);
        assertThrows(SocketTimeoutException.class,
                () -> receiver.receive(new DatagramPacket(new byte[128], 128)));
    }
}
