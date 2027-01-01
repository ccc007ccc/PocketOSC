package io.pocketosc.pose;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;

import io.pocketosc.core.Vec3;
import io.pocketosc.solve.FaceDetail;

/** One aligned face per frame. All buffers, sessions and the crop live on CameraX's analysis thread. */
final class GlrEngine implements AutoCloseable {
    private static final int SIDE = 448;
    private final Bitmap crop = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
    private final Canvas canvas = new Canvas(crop);
    private final Matrix transform = new Matrix();
    private final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final float[] affine = new float[9];
    private final int[] pixels = new int[SIDE * SIDE];
    private final byte[] rgb = new byte[pixels.length * 3];
    private final GlrRuntime runtime;

    GlrEngine(GlrRuntime runtime) { this.runtime = runtime; }

    private boolean prepare(Bitmap frame, Vec3[] face) {
        if (face.length < 468) return false;
        // The detector and both regressors use this same unmirrored image and timestamp.
        // Use both outer eye corners for roll, with a height guard against excessive zoom in profile.
        Vec3 r = face[33], l = face[263];
        double dx = l.x() - r.x(), dy = l.y() - r.y(), distance = Math.hypot(dx, dy);
        double height = face[152].subtract(face[10]).length();
        if (!(distance >= 24 && height >= 45 && distance > .28 * height)) return false;
        double scale = Math.min(164 / distance, 326 / height);
        double a = scale * dx / distance, b = scale * dy / distance;
        double cx = (l.x() + r.x()) * .5, cy = (l.y() + r.y()) * .5;
        if (!(cx >= 0 && cy >= 0 && cx < frame.getWidth() && cy < frame.getHeight())) return false;
        affine[0] = (float) a;
        affine[1] = (float) b;
        affine[2] = (float) (224 - a * cx - b * cy);
        affine[3] = (float) -b;
        affine[4] = (float) a;
        affine[5] = (float) (176 + b * cx - a * cy);
        affine[8] = 1;
        transform.setValues(affine);
        canvas.drawColor(Color.BLACK);
        canvas.drawBitmap(frame, transform, filter);
        crop.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE);
        int i = 0;
        for (int pixel : pixels) {
            rgb[i++] = (byte) (pixel >> 16);
            rgb[i++] = (byte) (pixel >> 8);
            rgb[i++] = (byte) pixel;
        }
        return true;
    }

    FaceDetail estimate(Bitmap frame, Vec3[] face) {
        return prepare(frame, face) ? runtime.estimate(rgb) : FaceDetail.NONE;
    }

    @Override public void close() {
        try { runtime.close(); } finally { crop.recycle(); }
    }
}
