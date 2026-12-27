package io.pocketosc.osc;

import io.pocketosc.core.Quat;
import io.pocketosc.core.Tracker;
import io.pocketosc.core.Vec3;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Fixed OSC addresses and type tags are encoded once per destination. */
final class TrackerPackets {
    private final VectorPacket position;
    private final VectorPacket rotation;

    TrackerPackets(String id, InetAddress address, int port) {
        String path = "/tracking/trackers/" + id;
        position = new VectorPacket(path + "/position", address, port);
        rotation = new VectorPacket(path + "/rotation", address, port);
    }

    void setAlignment(Vec3 head, double yawDegrees) {
        position.set(head.x(), head.y(), head.z());
        rotation.set(0, yawDegrees, 0);
    }

    void set(Tracker tracker) {
        Vec3 p = tracker.position();
        position.set(p.x(), p.y(), p.z());

        Quat q = tracker.rotation();
        double x = q.x(), y = q.y(), z = q.z(), w = q.w();
        double norm2 = x*x + y*y + z*z + w*w;
        if (!Double.isFinite(norm2) || norm2 < Double.MIN_NORMAL) {
            throw new IllegalArgumentException("Invalid tracker quaternion");
        }
        // Unity applies Z, X, Y in that order, so R = Ry * Rx * Rz.
        double k = 2 / norm2;
        double r10 = k * (x*y + z*w);
        double r11 = 1 - k * (x*x + z*z);
        double cosPitch = Math.hypot(r10, r11);
        double pitch = Math.atan2(k * (w*x - y*z), cosPitch);
        double yaw, roll;
        if (cosPitch < 1e-7) {
            // At ±90° pitch yaw and roll share an axis. Preserve their combined rotation.
            yaw = Math.atan2(k * (w*y - x*z), 1 - k * (y*y + z*z));
            roll = 0;
        } else {
            yaw = Math.atan2(k * (w*y + x*z), 1 - k * (x*x + y*y));
            roll = Math.atan2(r10, r11);
        }
        rotation.set(Math.toDegrees(pitch), Math.toDegrees(yaw), Math.toDegrees(roll));
    }

    void send(DatagramSocket socket) throws IOException {
        socket.send(position.packet);
        socket.send(rotation.packet);
    }

    private static final class VectorPacket {
        final DatagramPacket packet;
        private final ByteBuffer bytes;

        VectorPacket(String path, InetAddress address, int port) {
            byte[] name = path.getBytes(StandardCharsets.US_ASCII);
            // OSC strings need a terminator even if the text already fills a 4-byte word.
            int pathSize = (name.length + 4) & ~3;
            bytes = ByteBuffer.allocate(pathSize + 8 + 12).order(ByteOrder.BIG_ENDIAN);
            bytes.put(name);
            bytes.position(pathSize);
            bytes.put(",fff".getBytes(StandardCharsets.US_ASCII));
            packet = new DatagramPacket(bytes.array(), bytes.capacity(), address, port);
        }

        void set(double x, double y, double z) {
            if (!Float.isFinite((float) x) || !Float.isFinite((float) y) || !Float.isFinite((float) z)) {
                throw new IllegalArgumentException("OSC arguments must be finite float32 values");
            }
            bytes.position(bytes.capacity() - 12);
            bytes.putFloat((float) x).putFloat((float) y).putFloat((float) z);
        }
    }
}
