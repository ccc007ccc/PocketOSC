package io.pocketfbt.solve;

import io.pocketfbt.core.Joint;
import io.pocketfbt.core.Landmark;
import io.pocketfbt.core.Observation;
import io.pocketfbt.core.Vec3;

import static io.pocketfbt.core.Joint.*;

/** Reconstruct camera-space points from a body-relative skeleton and its image observations. */
final class CameraPose {
    private static final Joint[] JOINTS = Joint.values();
    private final Vec3[] points = new Vec3[JOINTS.length];

    Vec3 point(Joint joint) {
        return points[joint.ordinal()];
    }

    Vec3 midpoint(Joint a, Joint b) {
        return point(a).add(point(b)).scale(0.5);
    }

    static CameraPose reconstruct(Observation input) {
        double f = input.focalPixels();
        if (input.width() <= 0 || input.height() <= 0 || !Double.isFinite(f) || f <= 0) return null;

        // Pinhole fit, assuming a centred principal point in the upright, unmirrored frame.
        // For each ray (a,b,1), tx - a*tz = -(x - a*z), similarly for y. Subtract
        // the weighted means to eliminate tx,ty, then solve the scalar least squares for tz.
        CameraPose pose = new CameraPose();
        double weight = 0, sumA = 0, sumB = 0, sumX = 0, sumY = 0;
        double sumRays = 0, sumProducts = 0, sumSquares = 0;
        for (Joint joint : JOINTS) {
            if (joint == NOSE) continue; // A headset can obscure it even in the calibration pose.
            Landmark mark = input.get(joint);
            if (mark == null || !Double.isFinite(mark.confidence()) || mark.confidence() < 0.35
                    || !(mark.u() >= 0 && mark.u() <= 1 && mark.v() >= 0 && mark.v() <= 1)
                    || mark.point() == null || !mark.point().finite()) continue;
            Vec3 p = mark.point();
            pose.points[joint.ordinal()] = p;
            double w = Math.min(1, mark.confidence());
            // Count each foot mainly once. Toes and heels are primarily orientation cues.
            if (joint == LEFT_HEEL || joint == RIGHT_HEEL || joint == LEFT_TOE || joint == RIGHT_TOE) {
                w *= 0.25;
            }
            double a = (mark.u() - 0.5) * input.width() / f;
            double b = (mark.v() - 0.5) * input.height() / f;
            double x = p.x() - a * p.z();
            double y = p.y() - b * p.z();
            weight += w;
            sumA += w * a;
            sumB += w * b;
            sumX += w * x;
            sumY += w * y;
            sumRays += w * (a * a + b * b);
            sumProducts += w * (a * x + b * y);
            sumSquares += w * (x * x + y * y);
        }
        if (pose.point(LEFT_HIP) == null || pose.point(RIGHT_HIP) == null
                || pose.point(LEFT_ANKLE) == null || pose.point(RIGHT_ANKLE) == null) return null;

        double variance = sumRays - (sumA * sumA + sumB * sumB) / weight;
        if (variance < weight * 1e-4) return null;
        double covariance = sumProducts - (sumA * sumX + sumB * sumY) / weight;
        double tz = covariance / variance;
        double error = sumSquares - (sumX * sumX + sumY * sumY) / weight - covariance * tz;
        if (error > weight * 0.20 * 0.20) return null;

        Vec3 offset = new Vec3((sumA * tz - sumX) / weight, (sumB * tz - sumY) / weight, tz);
        if (!offset.finite()) return null;
        for (int i = 0; i < pose.points.length; i++) {
            if (pose.points[i] == null) continue;
            Vec3 p = pose.points[i].add(offset);
            if (!p.finite() || p.z() <= 0.05 || p.z() > 15) return null;
            pose.points[i] = p;
        }
        return pose;
    }
}
