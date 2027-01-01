package io.pocketosc.core;

/** Bit 0 is OSC tracker 1. A custom layout never compacts gaps in the IDs. */
public record TrackerSelection(int mask) {
    public static final int ALL = (1 << TrackingFrame.MAX_POINTS) - 1;

    public TrackerSelection {
        if (mask < 1 || mask > ALL) throw new IllegalArgumentException("Invalid tracker selection");
    }

    public static TrackerSelection preset(int count) {
        if (count != 1 && count != 3 && count != 5 && count != 6) {
            throw new IllegalArgumentException("Use 1, 3, 5 or 6 points, or a custom selection");
        }
        return new TrackerSelection((1 << count) - 1);
    }

    public boolean includes(int id) {
        return id >= 1 && id <= TrackingFrame.MAX_POINTS && (mask & (1 << (id - 1))) != 0;
    }
}
