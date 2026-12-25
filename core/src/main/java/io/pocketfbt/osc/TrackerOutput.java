package io.pocketfbt.osc;

import io.pocketfbt.core.TrackingFrame;
import io.pocketfbt.core.Vec3;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Objects;
import java.util.function.Consumer;

/** One calibrated session. A single worker consumes a one-frame mailbox. */
public final class TrackerOutput implements AutoCloseable {
    private final Object lock = new Object();
    private OscSender active;
    private TrackingFrame pending;
    private Vec3 calibrationHead;
    private long lastTimestamp = Long.MIN_VALUE;
    private boolean closed;

    /** Invalid endpoints throw synchronously. A transmission failure calls onError once on the worker. */
    public TrackerOutput(String ipv4, int port, Consumer<String> onError) {
        InetSocketAddress endpoint = OscSender.validateEndpoint(ipv4, port);
        Objects.requireNonNull(onError);
        Thread worker = new Thread(() -> run(endpoint, onError), "PocketFBT-OSC");
        worker.setDaemon(true);
        worker.start();
    }

    /** The first submission fixes the alignment reference even if a newer frame replaces it. */
    public void submit(TrackingFrame frame, Vec3 calibrationHead) {
        synchronized (lock) {
            if (closed || frame.timestampNanos() <= lastTimestamp) return;
            if (lastTimestamp == Long.MIN_VALUE) this.calibrationHead = calibrationHead;
            lastTimestamp = frame.timestampNanos();
            pending = frame;
            lock.notify();
        }
    }

    private void run(InetSocketAddress endpoint, Consumer<String> onError) {
        try (OscSender sender = new OscSender(endpoint)) {
            synchronized (lock) {
                if (closed) return;
                active = sender;
            }
            boolean aligned = false;
            while (true) {
                TrackingFrame frame;
                Vec3 head;
                synchronized (lock) {
                    while (!closed && pending == null) lock.wait();
                    if (closed) return;
                    frame = pending;
                    pending = null;
                    head = calibrationHead;
                }
                if (!aligned) {
                    sender.align(head, 0);
                    aligned = true;
                }
                sender.send(frame);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            close();
        } catch (IOException | RuntimeException error) {
            // A concurrent close may deliberately interrupt socket I/O.
            if (stop()) {
                String message = error.getMessage();
                onError.accept(message == null ? error.getClass().getSimpleName() : message);
            }
        }
    }

    private boolean stop() {
        OscSender sender;
        synchronized (lock) {
            if (closed) return false;
            closed = true;
            pending = null;
            sender = active;
            active = null;
            lock.notify();
        }
        if (sender != null) sender.close();
        return true;
    }

    @Override public void close() {
        stop();
    }
}
