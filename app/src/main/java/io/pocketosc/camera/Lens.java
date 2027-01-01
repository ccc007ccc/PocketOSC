package io.pocketosc.camera;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The logical camera, a pinned physical output and a zoom setting are distinct choices. */
record Lens(String cameraId, String physicalId, Kind kind, float zoom, Optics optics) {
    enum Kind { ULTRA_WIDE, WIDE_ZOOM, MAIN, OTHER_REAR, FRONT, OTHER }

    String key() {
        if (physicalId != null) return "physical:" + cameraId + "/" + physicalId;
        return (kind == Kind.WIDE_ZOOM ? "widest:" : "camera:") + cameraId;
    }

    String label() {
        String id = physicalId == null ? cameraId : physicalId;
        return switch (kind) {
            case ULTRA_WIDE -> "后置超广角 · " + id;
            case WIDE_ZOOM -> String.format(Locale.ROOT, "后置 %s× · 系统变焦", zoom);
            case MAIN -> "后置 1×";
            case OTHER_REAR -> "后置镜头 · " + id;
            case FRONT -> "前置镜头 · " + id;
            case OTHER -> "相机 · " + id;
        };
    }

    /** Preserve a saved preference across a temporary failure. Try each candidate at most once. */
    static int choose(List<Lens> options, String preferred, Set<Integer> failed) {
        return choose(options, preferred, failed, false);
    }

    static int choose(List<Lens> options, String preferred, Set<Integer> failed, boolean preferFront) {
        int best = -1;
        int front = -1;
        for (int i = 0; i < options.size(); i++) {
            if (failed.contains(i)) continue;
            Lens lens = options.get(i);
            if (lens.key().equals(preferred)) return i;
            if (lens.kind == Kind.FRONT && front < 0) front = i;
            if (best == -1 || lens.kind.compareTo(options.get(best).kind) < 0) best = i;
        }
        return preferFront && front >= 0 ? front : best;
    }

    /** Focal length in units of the active sensor's width and height, respectively. */
    record Optics(double fx, double fy) {
        static final Optics UNKNOWN = new Optics(0, 0);

        private boolean known() {
            return fx > 0 && fy > 0 && Double.isFinite(fx) && Double.isFinite(fy);
        }

        // Ignore tiny differences between logical metadata and the same physical main sensor.
        boolean widerThan(Optics main) {
            return known() && main.known() && Math.min(fx, fy) < Math.min(main.fx, main.fy) * 0.95;
        }

        double pixels(int width, int height, float zoom) {
            if (!known() || width <= 0 || height <= 0 || !(zoom > 0 && Float.isFinite(zoom))) return 0;
            // A 16:9 stream from a 4:3 active area crops vertically, keeping its horizontal FoV.
            double horizontal = Math.max(width, height) * Math.min(fx, fy);
            double vertical = Math.min(width, height) * Math.max(fx, fy);
            return Math.max(horizontal, vertical) * zoom;
        }
    }
}
