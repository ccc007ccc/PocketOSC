package io.pocketosc.core;

/** Right, up and forward are the positive axes of the calibrated tracking space. */
public record Vec3(double x, double y, double z) {
    public static final Vec3 ZERO = new Vec3(0, 0, 0);

    public Vec3 add(Vec3 v) { return new Vec3(x + v.x, y + v.y, z + v.z); }
    public Vec3 subtract(Vec3 v) { return new Vec3(x - v.x, y - v.y, z - v.z); }
    public Vec3 scale(double k) { return new Vec3(k * x, k * y, k * z); }
    public double dot(Vec3 v) { return x * v.x + y * v.y + z * v.z; }
    public Vec3 cross(Vec3 v) {
        return new Vec3(y * v.z - z * v.y, z * v.x - x * v.z, x * v.y - y * v.x);
    }
    public double length() { return Math.sqrt(dot(this)); }
    public Vec3 normalized() {
        double n = length();
        return n > 1e-10 && Double.isFinite(n) ? scale(1 / n) : ZERO;
    }
    public boolean finite() { return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z); }
}
