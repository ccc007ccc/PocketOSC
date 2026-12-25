package io.pocketfbt.core;

/** A complete set of calibrated trackers, timestamped at camera capture. */
public record TrackingFrame(long timestampNanos, Tracker waist, Tracker leftFoot, Tracker rightFoot) {}
