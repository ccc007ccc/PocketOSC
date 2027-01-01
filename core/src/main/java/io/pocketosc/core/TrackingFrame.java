package io.pocketosc.core;

/** Optional trackers never change slot when a neighbour drops out. IDs correspond to OSC paths. */
public record TrackingFrame(long timestampNanos, Tracker waist, Tracker leftFoot, Tracker rightFoot,
                            Tracker leftKnee, Tracker rightKnee, Tracker chest,
                            Tracker leftElbow, Tracker rightElbow) {
    public static final int MAX_POINTS = 8;

    public TrackingFrame(long time, Tracker waist, Tracker leftFoot, Tracker rightFoot,
                         Tracker leftKnee, Tracker rightKnee, Tracker chest) {
        this(time, waist, leftFoot, rightFoot, leftKnee, rightKnee, chest, null, null);
    }

    public TrackingFrame(long time, Tracker waist, Tracker leftFoot, Tracker rightFoot) {
        this(time, waist, leftFoot, rightFoot, null, null, null);
    }

    public Tracker tracker(int id) {
        return switch (id) {
            case 1 -> waist;
            case 2 -> leftFoot;
            case 3 -> rightFoot;
            case 4 -> leftKnee;
            case 5 -> rightKnee;
            case 6 -> chest;
            case 7 -> leftElbow;
            case 8 -> rightElbow;
            default -> throw new IllegalArgumentException("Invalid tracker ID");
        };
    }

    public int mask() {
        int mask = 0;
        for (int id = 1; id <= MAX_POINTS; id++) {
            if (tracker(id) != null) mask |= 1 << (id - 1);
        }
        return mask;
    }
}
