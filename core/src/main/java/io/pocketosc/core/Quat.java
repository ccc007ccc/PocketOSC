package io.pocketosc.core;

/** Unit quaternion for a tracker-local to room rotation. */
public record Quat(double x, double y, double z, double w) {
    public static final Quat IDENTITY = new Quat(0, 0, 0, 1);

    public boolean finite() {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && Double.isFinite(w);
    }

    public Quat normalized() {
        double norm = Math.sqrt(x*x + y*y + z*z + w*w);
        if (!(norm > 1e-10) || !Double.isFinite(norm)) return IDENTITY;
        return new Quat(x / norm, y / norm, z / norm, w / norm);
    }

    /** Columns of an orthonormal rotation matrix. Select a large diagonal near a half turn. */
    public static Quat fromBasis(Vec3 r, Vec3 u, Vec3 f) {
        double trace = r.x() + u.y() + f.z();
        Quat q;
        if (trace > 0) {
            double s = 2 * Math.sqrt(1 + trace);
            q = new Quat((u.z()-f.y())/s, (f.x()-r.z())/s, (r.y()-u.x())/s, s/4);
        } else if (r.x() > u.y() && r.x() > f.z()) {
            double s = 2 * Math.sqrt(1 + r.x() - u.y() - f.z());
            q = new Quat(s/4, (r.y()+u.x())/s, (r.z()+f.x())/s, (u.z()-f.y())/s);
        } else if (u.y() > f.z()) {
            double s = 2 * Math.sqrt(1 + u.y() - r.x() - f.z());
            q = new Quat((r.y()+u.x())/s, s/4, (u.z()+f.y())/s, (f.x()-r.z())/s);
        } else {
            double s = 2 * Math.sqrt(1 + f.z() - r.x() - u.y());
            q = new Quat((r.z()+f.x())/s, (u.z()+f.y())/s, s/4, (r.y()-u.x())/s);
        }
        return q.normalized();
    }

    public Vec3 rotate(Vec3 v) {
        Vec3 axis = new Vec3(x, y, z);
        Vec3 t = axis.cross(v).scale(2);
        return v.add(t.scale(w)).add(axis.cross(t));
    }

    public Quat slerp(Quat other, double t) {
        double dot = x*other.x + y*other.y + z*other.z + w*other.w;
        // q and -q describe the same rotation. Interpolate along the short arc.
        double a = 1 - t, b = t;
        if (Math.abs(dot) < 0.9995) {
            double theta = Math.acos(Math.abs(dot));
            a = Math.sin(a * theta) / Math.sin(theta);
            b = Math.sin(b * theta) / Math.sin(theta);
        }
        if (dot < 0) b = -b;
        return new Quat(a*x + b*other.x, a*y + b*other.y, a*z + b*other.z, a*w + b*other.w).normalized();
    }
}
