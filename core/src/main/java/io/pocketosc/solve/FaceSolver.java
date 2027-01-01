package io.pocketosc.solve;

import io.pocketosc.core.FaceFrame;
import io.pocketosc.core.Joint;
import io.pocketosc.core.Observation;
import io.pocketosc.core.Vec3;

import java.util.LinkedHashMap;
import java.util.Map;

import static io.pocketosc.core.Joint.*;

/** Single subject, upright unmirrored camera input. Called on the serial analysis thread. */
public final class FaceSolver {
    public static final String BLINK = "EyesClosedAmount", PITCH = "Pitch", YAW = "Yaw";
    private static final String[] DIGITS = {"Thumb", "Index", "Middle", "Ring", "Little"};
    private static final String UPPER = "PocketOSC/Upper/";
    private FaceFrame previous = FaceFrame.EMPTY;
    private long last;
    private final Map<String, Float> values = new LinkedHashMap<>();
    private Map<String, Float> weights;
    private double dt, timeConstant;

    /** Face x/y/z share a common scale, hands are 21 points each in world coordinates. */
    public FaceFrame solve(Observation pose, Map<String, Float> blends, Vec3[] face,
                           Vec3[] left, Vec3[] right, PoseSolver.Smoothing smoothing) {
        return solve(pose, blends, face, left, right, smoothing, null);
    }

    public FaceFrame solve(Observation pose, Map<String, Float> blends, Vec3[] face,
                           Vec3[] left, Vec3[] right, PoseSolver.Smoothing smoothing, FaceDetail detail) {
        dt = (pose.timestampNanos() - last) * 1e-9;
        last = pose.timestampNanos();
        if (dt <= 0 || dt > .22) previous = FaceFrame.EMPTY;
        timeConstant = switch (smoothing) {
            case STABLE -> .070;
            case BALANCED -> .038;
            case RESPONSIVE -> .014;
        };
        values.clear();
        int visible = 0;
        if (face.length >= 468 && blends.containsKey("jawOpen") && blends.containsKey("eyeBlinkLeft")) {
            weights = blends;
            expressions(face, detail);
            if (detail != null) {
                put("v2/TongueOut", detail.tongueOut());
                put("v2/TongueX", detail.tongueX());
                put("v2/TongueY", detail.tongueY());
            }
            weights = null;
            visible |= FaceFrame.FACE;
        }
        if (hand("Left", left)) visible |= FaceFrame.LEFT;
        if (hand("Right", right)) visible |= FaceFrame.RIGHT;
        if (body(pose)) visible |= FaceFrame.UPPER;
        previous = new FaceFrame(visible, values);
        return previous;
    }

    private void put(String key, double target) {
        if (!Double.isFinite(target)) return;
        double range = key.equals(PITCH) ? 25 : key.equals(YAW) ? 35 : 1;
        target = Math.max(-range, Math.min(range, target));
        Float old = previous.values().get(key);
        if (old != null) {
            // Keep brief blinks and speech peaks. Filtering uses actual capture time.
            double tau = key.startsWith("v2/EyeLid") || key.startsWith("v2/EyeClosed") || key.equals(BLINK) ? .012 :
                    key.startsWith("v2/Mouth") || key.startsWith("v2/Jaw") || key.startsWith("v2/Tongue") ? timeConstant * .42 : timeConstant;
            target = old + (target - old) * (1 - Math.exp(-dt / tau));
        }
        values.put(key, (float) target);
    }

    private double w(String key) {
        float weight = weights.getOrDefault(key, 0f);
        return Float.isFinite(weight) ? Math.min(1, Math.max(0, weight)) : 0;
    }

    private static double unit(double value) {
        return Double.isFinite(value) ? Math.max(0, Math.min(1, value)) : 0;
    }

    // Blendshapes can miss a small but visible lip opening. Project onto the face's own
    // vertical axis, so head roll and a sideways smile do not turn into jaw movement.
    private static double mouthGap(Vec3[] face, Vec3 vertical, double span) {
        if (!(span > 1e-6)) return 0;
        double gap = face[14].subtract(face[13]).dot(vertical) / span;
        // Normalize by outer eye distance. Ignore the first 1.5% as landmark noise.
        return unit((gap - .015) / .365);
    }

    private static double blink(Vec3[] face, boolean left, double score, double span) {
        if (score <= .2 || !(span > 1e-6)) return score;
        double width = face[left ? 263 : 33].subtract(face[left ? 362 : 133]).length();
        if (!(width > .12 * span && width < .46 * span)) return score;
        double opening = face[left ? 374 : 145].subtract(face[left ? 386 : 159]).length() / width;
        // A narrow eye alone isn't a blink. Require independent support from the model.
        double closure = unit((.18 - opening) / .11) * unit((score - .2) / .25);
        return Math.max(score, closure);
    }

    private void expressions(Vec3[] face, FaceDetail detail) {
        Vec3 eyeLine = face[263].subtract(face[33]);
        Vec3 across = eyeLine.normalized();
        Vec3 down = face[152].subtract(face[10]).normalized();
        Vec3 vertical = down.subtract(across.scale(across.dot(down))).normalized();
        double span = eyeLine.length();
        double closed = 0, gazeX = 0, gazeY = 0, lids = 0, smile = 0;
        for (String side : new String[]{"Left", "Right"}) {
            double blink = blink(face, side.equals("Left"), w("eyeBlink" + side), span);
            if (detail != null) {
                double closure = side.equals("Left") ? detail.blinkLeft() : detail.blinkRight();
                blink = Math.max(blink, closure * unit((w("eyeBlink" + side) - .08) / .18));
            }
            double x = (side.equals("Left") ? 1 : -1) * (w("eyeLookIn" + side) - w("eyeLookOut" + side));
            double y = w("eyeLookUp" + side) - w("eyeLookDown" + side);
            double lid = .75 * (1 - blink) + .25 * w("eyeWide" + side);
            closed += blink * .5;
            lids += lid * .5;
            gazeX += x * .5;
            gazeY += y * .5;
            put("v2/Eye" + side + "X", x);
            put("v2/Eye" + side + "Y", y);
            put("v2/EyeLid" + side, lid);
            put("v2/EyeClosed" + side, blink);
            put("v2/EyeWide" + side, w("eyeWide" + side));
            put("v2/EyeSquint" + side, w("eyeSquint" + side));
            put("v2/BrowLowerer" + side, w("browDown" + side));
            put("v2/BrowInnerUp" + side, w("browInnerUp"));
            put("v2/BrowOuterUp" + side, w("browOuterUp" + side));
            put("v2/CheekSquint" + side, w("cheekSquint" + side));
            put("v2/NoseSneer" + side, w("noseSneer" + side));
            put("v2/MouthCornerPull" + side, w("mouthSmile" + side));
            put("v2/MouthSmile" + side, w("mouthSmile" + side));
            put("v2/MouthFrown" + side, w("mouthFrown" + side));
            put("v2/MouthUpperUp" + side, w("mouthUpperUp" + side));
            put("v2/MouthLowerDown" + side, w("mouthLowerDown" + side));
            put("v2/MouthStretch" + side, w("mouthStretch" + side));
            put("v2/MouthDimple" + side, w("mouthDimple" + side));
            put("v2/MouthPress" + side, w("mouthPress" + side));
            smile += .5 * (w("mouthSmile" + side) - w("mouthFrown" + side));
        }
        put(BLINK, closed);
        put(PITCH, -25 * gazeY);
        put(YAW, 35 * gazeX);
        put("v2/EyeLid", lids);
        put("v2/EyeX", gazeX);
        put("v2/EyeY", gazeY);
        put("v2/BrowInnerUp", w("browInnerUp"));
        put("v2/CheekPuffSuck", w("cheekPuff"));
        double gap = mouthGap(face, vertical, span);
        if (detail != null) gap = Math.max(gap, detail.jaw());
        put("v2/JawOpen", Math.max(w("jawOpen"), gap));
        put("v2/JawX", w("jawRight") - w("jawLeft"));
        put("v2/JawZ", w("jawForward"));
        put("v2/MouthClosed", w("mouthClose"));
        put("v2/MouthX", w("mouthRight") - w("mouthLeft"));
        put("v2/LipPucker", w("mouthPucker"));
        put("v2/LipFunnel", w("mouthFunnel"));
        put("v2/LipSuckUpper", w("mouthRollUpper"));
        put("v2/LipSuckLower", w("mouthRollLower"));
        put("v2/MouthRaiserUpper", w("mouthShrugUpper"));
        put("v2/MouthRaiserLower", w("mouthShrugLower"));
        put("v2/SmileFrown", smile);
        // Camera +X points towards the subject's left. Positive yaw looks to their right.
        Vec3 aim = down.cross(across).normalized();
        if (aim.length() > .99) {
            put("v2/Head/Yaw", Math.atan2(-aim.x(), -aim.z()) / (Math.PI / 2));
            put("v2/Head/Pitch", Math.asin(Math.max(-1, Math.min(1, aim.y()))) / (Math.PI / 2));
            put("v2/Head/Roll", Math.atan2(-across.y(), across.x()) / (Math.PI / 2));
        }
    }

    private static double angle(Vec3 a, Vec3 b) {
        return Math.acos(Math.max(-1, Math.min(1, a.normalized().dot(b.normalized()))));
    }

    private boolean hand(String side, Vec3[] points) {
        if (points.length != 21) return false;
        for (Vec3 point : points) if (point == null || !point.finite()) return false;
        if (points[9].subtract(points[0]).length() < .001) return false;
        for (int i = 1; i < 21; i++) {
            int from = (i - 1) % 4 == 0 ? 0 : i - 1;
            if (points[i].subtract(points[from]).length() < .0001) return false;
        }
        double sum = 0;
        String prefix = "PocketOSC/Hand/" + side + "/";
        for (int i = 0; i < 5; i++) {
            int start = 1 + 4 * i;
            Vec3 lastBone = points[start].subtract(points[0]);
            double bend = 0;
            for (int j = start; j < start + 3; j++) {
                Vec3 bone = points[j + 1].subtract(points[j]);
                bend += angle(lastBone, bone);
                lastBone = bone;
            }
            double curl = Math.max(0, Math.min(1, (bend - (i == 0 ? .55 : .28)) / (i == 0 ? 1.6 : 3.4)));
            put(prefix + DIGITS[i], curl);
            if (i != 0) sum += .25 * curl;
        }
        put(prefix + "Grip", sum);
        return true;
    }

    private static Vec3 joint(Observation pose, Joint id) {
        var point = pose.get(id);
        return point != null && point.visible() ? point.point() : null;
    }

    private boolean body(Observation pose) {
        Vec3 left = joint(pose, LEFT_SHOULDER), right = joint(pose, RIGHT_SHOULDER);
        if (left == null || right == null) return false;
        Vec3 axis = left.subtract(right);
        if (axis.length() < .08) return false;
        put(UPPER + "Lean", Math.atan2(-axis.y(), axis.x()) / (Math.PI / 3));
        put(UPPER + "Turn", Math.atan2(-axis.z(), axis.x()) / (Math.PI / 2));
        Vec3 center = left.add(right).scale(.5);
        arm("Left", center, left, joint(pose, LEFT_ELBOW), joint(pose, LEFT_WRIST));
        arm("Right", center, right, joint(pose, RIGHT_ELBOW), joint(pose, RIGHT_WRIST));
        return true;
    }

    private void arm(String side, Vec3 center, Vec3 shoulder, Vec3 elbow, Vec3 wrist) {
        if (elbow == null) return;
        Vec3 upper = elbow.subtract(shoulder);
        if (upper.length() < .05) return;
        String prefix = UPPER + side + "/";
        put(prefix + "Raise", angle(upper, new Vec3(0, 1, 0)) / Math.PI);
        put(prefix + "Out", (side.equals("Left") ? 1 : -1) * upper.normalized().x());
        if (wrist == null || wrist.subtract(elbow).length() < .05) return;
        put(prefix + "Bend", angle(upper, wrist.subtract(elbow)) / Math.PI);
        Vec3 hand = wrist.subtract(center);
        put(prefix + "WristX", -hand.x());
        put(prefix + "WristY", -hand.y());
        put(prefix + "WristZ", -hand.z());
    }
}
