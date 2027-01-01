package io.pocketosc;

import java.util.function.Consumer;

import io.pocketosc.core.Observation;
import io.pocketosc.core.TrackingFrame;
import io.pocketosc.core.TrackerSelection;
import io.pocketosc.osc.OscSender;
import io.pocketosc.osc.TrackerOutput;
import io.pocketosc.solve.PoseSolver;

/** One explicit calibration attempt. Only the analyzer updates the solver. */
public final class TrackingSession implements AutoCloseable {
    public record Settings(int heightCm, String address, int port, TrackerSelection selection) {
        public Settings(int heightCm, String address, int port, int points) {
            this(heightCm, address, port, TrackerSelection.preset(points));
        }
        Settings(int heightCm, String address, int port) { this(heightCm, address, port, 5); }
        public Settings {
            java.util.Objects.requireNonNull(selection);
            if (heightCm < 50 || heightCm > 300) throw new IllegalArgumentException("身高应在 50 到 300 厘米之间");
            if (port < 1 || port > 65535) throw new IllegalArgumentException("端口应在 1 到 65535 之间");
            address = address.trim();
            if (!address.isEmpty()) {
                try {
                    OscSender.validateEndpoint(address, port);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("请输入有效的单播 IPv4 地址，或留空仅在本机追踪");
                }
            }
        }
        public boolean local() { return address.isEmpty(); }
    }

    record Result(boolean calibrated, double progress, TrackingFrame trackers, boolean estimatedFloor,
                  PoseSolver.CalibrationHint hint) {
        boolean completeLowerBody() {
            return trackers != null && trackers.waist() != null && trackers.leftFoot() != null && trackers.rightFoot() != null;
        }
    }
    final Settings settings;
    private final PoseSolver solver;
    private final TrackerOutput output;
    private volatile boolean closed;

    TrackingSession(Settings settings, Consumer<String> onError) {
        this.settings = settings;
        solver = new PoseSolver(settings.heightCm() / 100.0, settings.selection());
        output = settings.local() ? null : new TrackerOutput(settings.address(), settings.port(), onError);
    }

    void setSmoothing(PoseSolver.Smoothing value) { solver.setSmoothing(value); }

    Result process(Observation input) {
        return process(input, 0);
    }

    Result process(Observation input, long deadline) {
        if (closed) return null;
        if (deadline != 0 && FrameWatchdog.expired(System.nanoTime(), deadline)) return expired();
        boolean calibrating = !solver.calibrated();
        TrackingFrame frame = solver.update(input);
        if (closed) return null;
        if (deadline != 0 && FrameWatchdog.expired(System.nanoTime(), deadline)) {
            if (calibrating) solver.reset();
            return result(null);
        }
        if (frame != null && output != null) output.submit(frame, solver.calibrationHead(), deadline);
        return result(frame);
    }

    /** A dropped input breaks a standing attempt without discarding a completed calibration. */
    Result expired() {
        if (closed) return null;
        if (!solver.calibrated()) solver.reset();
        return result(null);
    }

    private Result result(TrackingFrame frame) {
        return new Result(solver.calibrated(), solver.progress(), frame, solver.estimatedFloor(), solver.calibrationHint());
    }

    @Override public void close() {
        closed = true;
        if (output != null) output.close();
    }
}
