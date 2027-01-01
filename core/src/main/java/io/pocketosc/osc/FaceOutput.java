package io.pocketosc.osc;

import io.pocketosc.core.FaceFrame;
import io.pocketosc.solve.FaceSolver;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** OSC eye controls plus opt-in avatar floats. Resets only channels driven by this session. */
public final class FaceOutput implements AutoCloseable {
    public record Options(boolean nativeFace, boolean expressions, boolean hands, boolean upper) {
        boolean accepts(String key) {
            if (key.startsWith("v2/")) return expressions;
            if (key.startsWith("PocketOSC/Hand/")) return hands;
            if (key.startsWith("PocketOSC/Upper/")) return upper;
            return key.equals(FaceSolver.BLINK) || key.equals(FaceSolver.PITCH);
        }
    }

    private static final String[] TRACKING_FLAGS = {"EyeTrackingActive", "ExpressionTrackingActive", "LipTrackingActive"};
    private static final long HOLD_NS = 200_000_000L;
    private final Options options;
    private final InetSocketAddress endpoint;
    private final Map<String, Channel> channels = new HashMap<>();
    private boolean closed;
    private FaceFrame pending;
    private long expires;

    public FaceOutput(String address, int port, Options options, Consumer<String> onError) {
        endpoint = OscSender.validateEndpoint(address, port);
        this.options = Objects.requireNonNull(options);
        Objects.requireNonNull(onError);
        Thread worker = new Thread(() -> run(onError), "PocketOSC-Face");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void submit(FaceFrame frame, long deadline) {
        if (closed) return;
        pending = Objects.requireNonNull(frame);
        expires = deadline;
        notifyAll();
    }

    private void run(Consumer<String> onError) {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(false);
            boolean driving = false;
            long faceUntil = 0, refreshFlagsAt = 0;
            FaceTrackingV1 nativePacket = new FaceTrackingV1();
            byte[] payload = nativePacket.encode(FaceFrame.EMPTY);
            DatagramPacket nativeMessage = new DatagramPacket(payload, payload.length, endpoint);
            while (true) {
                FaceFrame frame;
                boolean done;
                synchronized (this) {
                    if (!closed && pending == null) wait(driving ? 50 : 0);
                    done = closed;
                    frame = !done && pending != null && (expires == 0 || System.nanoTime() - expires < 0)
                            ? pending : FaceFrame.EMPTY;
                    pending = null;
                }
                long now = System.nanoTime();
                for (var entry : frame.values().entrySet()) {
                    String key = entry.getKey();
                    if (!options.accepts(key) || !Float.isFinite(entry.getValue())) continue;
                    float second = key.equals(FaceSolver.PITCH) ? frame.value(FaceSolver.YAW) : 0;
                    if (!Float.isFinite(second)) continue;
                    Channel channel = channels.computeIfAbsent(key, k -> new Channel(k, endpoint));
                    channel.update(socket, entry.getValue(), second, now);
                }
                if ((options.nativeFace || options.expressions) && frame.detected(FaceFrame.FACE) &&
                        frame.values().containsKey("v2/EyeLid") && frame.values().containsKey("v2/JawOpen")) {
                    if (options.nativeFace) {
                        nativePacket.encode(frame);
                        socket.send(nativeMessage);
                    }
                    // An avatar can reload or change during a session. Refresh its VRCFT switches too.
                    if (options.expressions && (faceUntil == 0 || now - refreshFlagsAt >= 0)) {
                        flags(socket, true);
                        refreshFlagsAt = now + 1_000_000_000L;
                    }
                    faceUntil = now + HOLD_NS;
                } else if (faceUntil != 0 && (done || now - faceUntil >= 0)) {
                    if (options.nativeFace) {
                        nativePacket.encode(FaceFrame.EMPTY);
                        socket.send(nativeMessage);
                    }
                    if (options.expressions) flags(socket, false);
                    faceUntil = 0;
                }
                driving = faceUntil != 0;
                for (Channel channel : channels.values()) {
                    if (channel.resetAt == 0) continue;
                    if (done || now - channel.resetAt >= 0) {
                        channel.send(socket, channel.neutral, 0);
                        channel.resetAt = 0;
                    } else driving = true;
                }
                if (done) return;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException error) {
            synchronized (this) {
                if (closed) return;
                closed = true;
            }
            onError.accept(error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName());
        }
    }

    private void flags(DatagramSocket socket, boolean active) throws IOException {
        for (String name : TRACKING_FLAGS) {
            byte[] path = ("/avatar/parameters/" + name).getBytes(StandardCharsets.US_ASCII);
            int type = (path.length + 4) & ~3;
            byte[] packet = java.util.Arrays.copyOf(path, type + 4);
            packet[type] = ',';
            packet[type + 1] = (byte) (active ? 'T' : 'F');
            socket.send(new DatagramPacket(packet, packet.length, endpoint));
        }
    }

    /** Fixed OSC strings with NUL padding and network-order float arguments. */
    private static final class Channel {
        final float neutral;
        final ByteBuffer data;
        final DatagramPacket packet;
        final int offset;
        final boolean gaze;
        long resetAt, refreshAt;

        // The target retains each avatar float. Refresh steady values to recover from UDP loss,
        // but do not resend dozens of unchanged parameters on every camera frame.
        void update(DatagramSocket socket, float a, float b, long now) throws IOException {
            float epsilon = gaze ? .1f : .003f;
            if (resetAt == 0 || now - refreshAt >= 0 || Math.abs(data.getFloat(offset) - a) >= epsilon ||
                    gaze && Math.abs(data.getFloat(offset + 4) - b) >= epsilon) {
                send(socket, a, b);
                refreshAt = now + 300_000_000L;
            }
            resetAt = now + HOLD_NS;
        }

        Channel(String key, InetSocketAddress endpoint) {
            neutral = FaceFrame.neutral(key);
            gaze = key.equals(FaceSolver.PITCH);
            String path = gaze ? "/tracking/eye/CenterPitchYaw" : key.equals(FaceSolver.BLINK)
                    ? "/tracking/eye/EyesClosedAmount" : "/avatar/parameters/" + key;
            byte[] bytes = path.getBytes(StandardCharsets.US_ASCII);
            int type = (bytes.length + 4) & ~3;
            offset = type + 4;
            data = ByteBuffer.allocate(offset + (gaze ? 8 : 4));
            data.put(bytes);
            data.position(type);
            data.put((gaze ? ",ff" : ",f").getBytes(StandardCharsets.US_ASCII));
            packet = new DatagramPacket(data.array(), data.capacity(), endpoint);
        }

        void send(DatagramSocket socket, float a, float b) throws IOException {
            data.putFloat(offset, a);
            if (gaze) data.putFloat(offset + 4, b);
            socket.send(packet);
        }
    }

    @Override public synchronized void close() {
        closed = true;
        pending = null;
        notifyAll();
    }
}
