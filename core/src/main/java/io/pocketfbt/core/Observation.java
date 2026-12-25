package io.pocketfbt.core;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** One upright, unmirrored source frame. Missing joints are absent from the map. */
public record Observation(long timestampNanos, int width, int height, double focalPixels,
                          Map<Joint, Landmark> joints) {
    public Observation {
        EnumMap<Joint, Landmark> copy = new EnumMap<>(Joint.class);
        copy.putAll(joints);
        joints = Collections.unmodifiableMap(copy);
    }

    public Landmark get(Joint joint) { return joints.get(joint); }
}
