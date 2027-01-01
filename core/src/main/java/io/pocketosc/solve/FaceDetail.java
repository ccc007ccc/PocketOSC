package io.pocketosc.solve;

/** Additional, same-frame measurements from Google's GLR v4 Small (729 points in the aligned 448 px crop). */
public record FaceDetail(double jaw, double blinkLeft, double blinkRight,
                         double tongueOut, double tongueX, double tongueY) {
    public static final FaceDetail NONE = new FaceDetail(0, 0, 0, 0, 0, 0);
    private static final int[] LEFT = {176, 182}, RIGHT = {547, 553};
    private static final int[] UPPER_LIP = {226, 227, 597}, LOWER_LIP = {233, 234, 603};
    private static final int[] LOWER_TEETH = {304, 659};
    // The 66 tongue points span 357..394 and 701..728, including a portion inside the mouth.
    private static final int[] ROOT = {376, 375, 717}, TIP = {393, 394, 721, 381};

    private static double ramp(double x, double low, double high) {
        double t = Math.min(1, Math.max(0, (x - low) / (high - low)));
        return t * t * (3 - 2 * t);
    }

    private static double mean(float[] values, int stride, int offset, int[] ids) {
        double sum = 0;
        for (int id : ids) sum += values[stride * id + offset];
        return sum / ids.length;
    }

    private static double signed(double amount, double deadZone, double maximum) {
        return Math.copySign(ramp(Math.abs(amount), deadZone, maximum), amount);
    }

    /** Project into a local frame so the numerical thresholds are independent of scale and roll. */
    private record Axes(float[] xy, double dx, double dy) {
        double shift(int[] to, int[] from, boolean vertical) {
            double x = mean(xy, 2, 0, to) - mean(xy, 2, 0, from);
            double y = mean(xy, 2, 1, to) - mean(xy, 2, 1, from);
            return (vertical ? y * dx - x * dy : x * dx + y * dy) / (dx * dx + dy * dy);
        }

        double closure(int top, int bottom, int[] corners) {
            int a = 2 * corners[0], b = 2 * corners[1];
            double width = Math.hypot(xy[a] - xy[b], xy[a + 1] - xy[b + 1]);
            if (width < 14) return 0;
            double u = xy[2 * bottom] - xy[2 * top], v = xy[2 * bottom + 1] - xy[2 * top + 1];
            double gap = (v * dx - u * dy) / (Math.hypot(dx, dy) * width);
            return 1 - ramp(gap, .025, .15);
        }
    }

    public static FaceDetail measure(float[] xy, float[] sigma) {
        if (xy.length != 1458 || sigma.length != 729) return NONE;
        for (float v : xy) if (!Float.isFinite(v)) return NONE;
        for (float v : sigma) if (!(v > 0 && Float.isFinite(v))) return NONE;
        double dx = mean(xy, 2, 0, LEFT) - mean(xy, 2, 0, RIGHT);
        double dy = mean(xy, 2, 1, LEFT) - mean(xy, 2, 1, RIGHT);
        double span = Math.hypot(dx, dy);
        // The aligned crop should contain the same frontal face, close to the predicted eye positions.
        if (span < 58 || span > 162 || dx < .93 * span ||
                Math.abs(mean(xy, 2, 0, RIGHT) + mean(xy, 2, 0, LEFT) - 448) > 90 ||
                Math.abs(mean(xy, 2, 1, RIGHT) + mean(xy, 2, 1, LEFT) - 352) > 90 ||
                Math.max(mean(sigma, 1, 0, LEFT), mean(sigma, 1, 0, RIGHT)) > .055 * span) return NONE;
        Axes axes = new Axes(xy, dx, dy);
        double gap = axes.shift(LOWER_LIP, UPPER_LIP, true);
        if (gap < -.08 || gap > 1 || mean(sigma, 1, 0, LOWER_LIP) > .06 * span) return NONE;
        double jaw = Math.max(0, Math.min(1, (gap - .025) / .51));
        double left = axes.closure(170, 179, LEFT), right = axes.closure(541, 550, RIGHT);
        double tip = mean(sigma, 1, 0, TIP) / span;
        double root = mean(sigma, 1, 0, ROOT) / span;
        double mid = axes.shift(TIP, LOWER_LIP, true) + gap * .5;
        double depth = axes.shift(TIP, LOWER_TEETH, true);
        double length = axes.shift(TIP, ROOT, true);
        double across = axes.shift(TIP, LOWER_LIP, false);
        double lean = axes.shift(TIP, ROOT, false);
        double out = 0;
        // GLR estimates hidden points even with closed lips. Require independent evidence from
        // the tip and the mouth anchors. Reject implausible or globally uncertain predictions.
        if (gap > .035 && mid > .015 && length > .20 && length < 1.1 &&
                Math.abs(across) < .52 && root < .05 && tip < .16) {
            double forward = ramp(depth, .020, .125) * ramp(length, .25, .37) * ramp(mid, .035, .12);
            // A sideways or curled tip can project inside the lip line. In this case GLR's
            // tip spread increases relative to the root. Only use it with a visible excursion.
            double excursion = Math.max(ramp(Math.abs(lean), .055, .14),
                    Math.max(ramp(depth, .005, .045), ramp(mid, .10, .16)));
            double partial = ramp(tip, .038, .064) * ramp(tip / root, 1.46, 2.1) * excursion;
            // A tip moving across the mouth may never pass below the teeth. Require lateral
            // displacement, extension from the root and separation from the upper lip together.
            double side = ramp(Math.abs(lean), .055, .14) * ramp(mid, .055, .125) *
                    ramp(length, .26, .345) * ramp(tip, .028, .046) * ramp(tip / root, 1.25, 1.53);
            out = ramp(gap, .035, .10) * Math.max(forward, .85 * Math.max(partial, side));
        }
        if (out < .055) out = 0;
        // +X is the user's right in unmirrored camera input, +Y points up.
        double x = signed(-(.6 * lean + .4 * across), .047, .18);
        double y = signed(-depth, .05, .22);
        return new FaceDetail(jaw, left, right, out, out * x, out * y);
    }
}
