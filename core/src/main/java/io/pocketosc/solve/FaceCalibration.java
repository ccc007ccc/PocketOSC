package io.pocketosc.solve;

import io.pocketosc.core.FaceFrame;

import java.util.LinkedHashMap;
import java.util.Map;

/** Optional, session-local neutral pose. Only filtered face controls are averaged. */
public final class FaceCalibration {
    public enum State { OFF, SAMPLING, READY, RETRY }

    // Give the player time to look back at the monitor after tapping the phone.
    private static final long SETTLE_NS = 800_000_000L;
    private static final long TIMEOUT_NS = 5_000_000_000L;
    private static final long GAP_NS = 250_000_000L;
    private static final long INTERVAL_NS = 50_000_000L;
    private static final int SAMPLES = 6;
    private static final String[] AXES = {
            "v2/Head/Yaw", "v2/Head/Pitch", "v2/Head/Roll", "v2/EyeX", "v2/EyeY"
    };
    private final Map<String, Float> mean = new LinkedHashMap<>();
    private State state = State.OFF;
    private int count;
    private long start, last;

    public State state() { return state; }
    public int progress() { return 100 * count / SAMPLES; }

    public void clear() {
        mean.clear();
        count = 0;
        state = State.OFF;
    }

    public void start(long now) {
        clear();
        state = State.SAMPLING;
        start = now;
    }

    private boolean relaxed(FaceFrame frame) {
        if (!frame.detected(FaceFrame.FACE) || frame.value(FaceSolver.BLINK) > .22f ||
                frame.value("v2/EyeLidLeft") < .5f || frame.value("v2/EyeLidRight") < .5f ||
                frame.value("v2/JawOpen") > .22f || frame.value("v2/TongueOut") > .05f) return false;
        for (String axis : AXES) {
            Float value = frame.values().get(axis);
            if (value == null || !Float.isFinite(value) || Math.abs(value) > .5f) return false;
        }
        return true;
    }

    private boolean steady(FaceFrame frame) {
        for (String key : AXES) {
            float tolerance = key.startsWith("v2/Head/") ? .045f : .095f;
            if (Math.abs(frame.value(key) - mean.get(key)) > tolerance) return false;
        }
        return true;
    }

    private void sample(FaceFrame frame, long time) {
        long elapsed = time - start;
        if (elapsed < SETTLE_NS) return;
        if (elapsed >= TIMEOUT_NS) {
            clear();
            state = State.RETRY;
            return;
        }
        boolean ready = relaxed(frame);
        if (!ready || count > 0 && (time - last > GAP_NS || !steady(frame))) {
            count = 0;
            mean.clear();
        }
        if (!ready || count > 0 && time - last < INTERVAL_NS) return;
        last = time;
        count++;
        for (var entry : frame.values().entrySet()) {
            String key = entry.getKey();
            if (key.startsWith("PocketOSC/") || key.startsWith("v2/Tongue") || !Float.isFinite(entry.getValue())) continue;
            float old = mean.getOrDefault(key, 0f);
            mean.put(key, old + (entry.getValue() - old) / count);
        }
        if (count == SAMPLES) state = State.READY;
    }

    private static float adjusted(String key, float value, float base) {
        if (key.startsWith("v2/EyeLid")) {
            // Preserve full closure and widening on either side of the open-eye reference.
            base = Math.max(.5f, Math.min(.9f, base));
            return value < base ? .75f * value / base : .75f + .25f * (value - base) / (1 - base);
        }
        if (key.equals(FaceSolver.PITCH) || key.equals(FaceSolver.YAW) ||
                key.startsWith("v2/Head/") || key.startsWith("v2/Eye") && (key.endsWith("X") || key.endsWith("Y")) ||
                key.equals("v2/MouthX") || key.equals("v2/JawX") || key.equals("v2/SmileFrown")) {
            float range = key.equals(FaceSolver.PITCH) ? 25f : key.equals(FaceSolver.YAW) ? 35f : 1f;
            return Math.max(-range, Math.min(range, value - base));
        }
        // Do not teach the model to erase a large expression held during setup.
        base = Math.min(.28f, Math.max(0f, base));
        return Math.max(0f, (value - base) / (1f - base));
    }

    /** Time is the monotonic capture time. Missing controls must stay missing. */
    public FaceFrame apply(FaceFrame frame, long time) {
        if (state == State.SAMPLING) sample(frame, time);
        if (state != State.READY || !frame.detected(FaceFrame.FACE)) return frame;
        Map<String, Float> result = new LinkedHashMap<>(frame.values());
        result.replaceAll((key, value) -> {
            Float base = mean.get(key);
            return base == null ? value : adjusted(key, value, base);
        });
        return new FaceFrame(frame.visible(), result);
    }
}
