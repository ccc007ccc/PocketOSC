package io.pocketosc.osc;

import io.pocketosc.core.TrackingFrame;
import io.pocketosc.core.Vec3;

import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.UnknownHostException;

/** Single-threaded VRChat output. Supply Unity-space poses in metres on a background thread. */
public final class OscSender implements Closeable {
    private final DatagramSocket socket;
    private final TrackerPackets[] slots = new TrackerPackets[TrackingFrame.MAX_POINTS];
    private final TrackerPackets head;

    public OscSender(String ipv4, int port) throws IOException {
        this(validateEndpoint(ipv4, port));
    }

    OscSender(InetSocketAddress endpoint) throws SocketException {
        InetAddress address = endpoint.getAddress();
        int port = endpoint.getPort();
        for (int i = 0; i < slots.length; i++) {
            slots[i] = new TrackerPackets(Integer.toString(i + 1), address, port);
        }
        head = new TrackerPackets("head", address, port);
        socket = new DatagramSocket();
        try {
            socket.setBroadcast(false);
        } catch (SocketException e) {
            socket.close();
            throw e;
        }
    }

    public void send(TrackingFrame frame) throws IOException {
        // Validate the whole frame before sending even the first packet.
        for (int i = 0; i < slots.length; i++) {
            var tracker = frame.tracker(i + 1);
            if (tracker != null) slots[i].set(tracker);
        }
        for (int i = 0; i < slots.length; i++) {
            if (frame.tracker(i + 1) != null) slots[i].send(socket);
        }
    }

    /** Call once at calibration with the head bone root. Repeated pulses trigger streaming alignment. */
    public void align(Vec3 headPosition, double yawDegrees) throws IOException {
        head.setAlignment(headPosition, yawDegrees);
        head.send(socket);
    }

    @Override public void close() {
        socket.close();
    }

    public static InetSocketAddress validateEndpoint(String value, int port) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid UDP port");
        return new InetSocketAddress(parseAddress(value), port);
    }

    // Literal dotted decimal only. Avoid DNS, shorthand, and ambiguous octal addresses.
    public static InetAddress parseAddress(String value) {
        if (value == null || !value.matches("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}")) {
            throw new IllegalArgumentException("Expected an IPv4 address");
        }
        String[] parts = value.split("\\.");
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            int octet = Integer.parseInt(parts[i]);
            if (octet > 255 || (parts[i].length() > 1 && parts[i].charAt(0) == '0')) {
                throw new IllegalArgumentException("Invalid IPv4 octet");
            }
            bytes[i] = (byte) octet;
        }
        if (bytes[0] == 0 || (bytes[0] & 0xff) >= 224) {
            throw new IllegalArgumentException("Expected a unicast IPv4 address");
        }
        try {
            return InetAddress.getByAddress(bytes);
        } catch (UnknownHostException impossible) {
            // getByAddress always accepts four bytes, without a name lookup.
            throw new AssertionError(impossible);
        }
    }
}
