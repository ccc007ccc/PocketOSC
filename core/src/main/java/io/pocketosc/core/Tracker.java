package io.pocketosc.core;

/** Position in metres and rotation in the same room coordinate system. */
public record Tracker(Vec3 position, Quat rotation) {}
