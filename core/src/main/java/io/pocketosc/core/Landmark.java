package io.pocketosc.core;

/** Normalized upright image coordinates and a metric body-relative point (right, down, away). */
public record Landmark(double u, double v, Vec3 point, double confidence) {
    public boolean visible() {
        return u >= 0 && u <= 1 && v >= 0 && v <= 1 && Double.isFinite(confidence)
                && confidence >= 0.35 && point != null && point.finite();
    }
}
