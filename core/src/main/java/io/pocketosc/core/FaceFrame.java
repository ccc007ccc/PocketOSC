package io.pocketosc.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Only bounded, named control values cross into the sender. No camera data. */
public record FaceFrame(int visible, Map<String, Float> values) {
    public static final int FACE = 1, LEFT = 2, RIGHT = 4, UPPER = 8;
    public static final FaceFrame EMPTY = new FaceFrame(0, Collections.emptyMap());

    public FaceFrame {
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public boolean detected(int part) { return (visible & part) != 0; }

    public float value(String key) { return values.getOrDefault(key, neutral(key)); }

    public static float neutral(String key) {
        return key.startsWith("v2/EyeLid") ? .75f : 0f;
    }
}
