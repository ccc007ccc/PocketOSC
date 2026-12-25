package io.pocketfbt.osc;

import io.pocketfbt.core.TrackingFrame;
import io.pocketfbt.core.Vec3;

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
    private final TrackerPackets waist;
    private final TrackerPackets leftFoot;
    private final TrackerPackets rightFoot;
    private final TrackerPackets head;

    public OscSender(String ipv4, int port) throws IOException {
        this(validateEndpoint(ipv4, port));
    }

    OscSender(InetSocketAddress endpoint) throws SocketException {
        InetAddress address = endpoint.getAddress();
        int port = endpoint.getPort();
        waist = new TrackerPackets("1", address, port);
        leftFoot = new TrackerPackets("2", address, port);
        rightFoot = new TrackerPackets("3", address, port);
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
        // Encode all six messages first so invalid poses never send a partial update.
        waist.set(frame.waist());
        leftFoot.set(frame.leftFoot());
        rightFoot.set(frame.rightFoot());
        waist.send(socket);
        leftFoot.send(socket);
        rightFoot.send(socket);
    }

    /** Call once at calibration with the head bone root. Repeated pulses trigger streaming alignment. */
    public void align(Vec3 headPosition, double yawDegrees) throws IOException {
        head.setAlignment(headPosition, yawDegrees);
        head.send(socket);
    }

    @Override public void close() {
        socket.close();
    }

    // Literal dotted decimal only. Avoid DNS, shorthand, and ambiguous octal addresses.
    public static InetSocketAddress validateEndpoint(String value, int port) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid UDP port");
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
            return new InetSocketAddress(InetAddress.getByAddress(bytes), port);
        } catch (UnknownHostException impossible) {
            // getByAddress always accepts four bytes, without a name lookup.
            throw new AssertionError(impossible);
        }
    }
}
