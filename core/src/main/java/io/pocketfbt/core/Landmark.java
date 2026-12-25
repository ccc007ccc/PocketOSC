package io.pocketfbt.core;

/** Normalized upright image coordinates and a metric body-relative point (right, down, away). */
public record Landmark(double u, double v, Vec3 point, double confidence) {}
