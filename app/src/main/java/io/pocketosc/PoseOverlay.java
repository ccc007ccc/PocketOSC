package io.pocketosc;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import io.pocketosc.pose.FaceAnalysis;
import io.pocketosc.core.Joint;
import io.pocketosc.core.Observation;

import static io.pocketosc.core.Joint.*;

/** CameraX applies preview mirroring here. Inference and OSC always use anatomical sides. */
public final class PoseOverlay extends View {
    private static final Joint[][] BONES = {
            {LEFT_SHOULDER, RIGHT_SHOULDER}, {LEFT_HIP, RIGHT_HIP},
            {LEFT_SHOULDER, LEFT_ELBOW}, {LEFT_ELBOW, LEFT_WRIST},
            {RIGHT_SHOULDER, RIGHT_ELBOW}, {RIGHT_ELBOW, RIGHT_WRIST},
            {LEFT_SHOULDER, LEFT_HIP}, {LEFT_HIP, LEFT_KNEE}, {LEFT_KNEE, LEFT_ANKLE},
            {LEFT_ANKLE, LEFT_HEEL}, {LEFT_HEEL, LEFT_TOE}, {LEFT_TOE, LEFT_ANKLE},
            {RIGHT_SHOULDER, RIGHT_HIP}, {RIGHT_HIP, RIGHT_KNEE}, {RIGHT_KNEE, RIGHT_ANKLE},
            {RIGHT_ANKLE, RIGHT_HEEL}, {RIGHT_HEEL, RIGHT_TOE}, {RIGHT_TOE, RIGHT_ANKLE}
    };
    /** The web controller needs the same topology. Do not expose the mutable drawing arrays. */
    public static Joint[][] bones() {
        Joint[][] copy = new Joint[BONES.length][];
        for (int i = 0; i < BONES.length; ++i) copy[i] = BONES[i].clone();
        return copy;
    }

    private static final Joint[] JOINTS = Joint.values();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] xy = new float[JOINTS.length * 2];
    private final Matrix imageToView = new Matrix();
    private final RectF bounds = new RectF();
    final Skeleton skeleton = new Skeleton();
    private final float dp;
    private float[] outline, leftHand, rightHand;

    public PoseOverlay(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    void clear() {
        outline = leftHand = rightHand = null;
        mapped = false;
        skeleton.clear();
        invalidate();
    }

    // Preview and analysis share a FIT_CENTER viewport. CameraX already rotated the
    // crop rectangle with its pixels. Apply front-camera mirroring only for display.
    void show(Observation pose, RectF crop, boolean front) {
        show(pose, crop, front, null);
    }

    void show(Observation pose, RectF crop, boolean front, FaceAnalysis face) {
        outline = leftHand = rightHand = null;
        skeleton.update(pose);
        bounds.set(0, 0, getWidth(), getHeight());
        if (bounds.isEmpty() || crop.isEmpty()) { mapped = false; invalidate(); return; }
        imageToView.setRectToRect(crop, bounds, Matrix.ScaleToFit.CENTER);
        if (front) imageToView.postScale(-1, 1, bounds.centerX(), bounds.centerY());
        for (Joint joint : JOINTS) {
            int i = joint.ordinal();
            if (!skeleton.visible(joint)) continue;
            xy[i*2] = skeleton.x(joint) * pose.width();
            xy[i*2+1] = skeleton.y(joint) * pose.height();
        }
        imageToView.mapPoints(xy);
        if (face != null) {
            outline = face.getOutline().clone();
            leftHand = face.getLeft().clone();
            rightHand = face.getRight().clone();
            imageToView.mapPoints(outline);
            imageToView.mapPoints(leftHand);
            imageToView.mapPoints(rightHand);
        }
        mapped = true;
        invalidate();
    }

    private boolean mapped;

    Matrix previewTransform() { return mapped ? new Matrix(imageToView) : null; }

    private void hand(Canvas canvas, float[] points, int color) {
        if (points.length != 42) return;
        paint.setColor(color);
        paint.setStrokeWidth(dp * 1.6f);
        for (int i = 1; i < 21; ++i) {
            int j = (i - 1) % 4 == 0 ? 0 : i - 1;
            canvas.drawLine(points[2*j], points[2*j+1], points[2*i], points[2*i+1], paint);
        }
        paint.setStrokeWidth(dp * 3);
        canvas.drawPoints(points, paint);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!mapped) return;
        for (int pass = 0; pass < 2; pass++) {
            paint.setColor(pass == 0 ? 0x99041518 : 0xff67ffda);
            paint.setStrokeWidth(dp * (pass == 0 ? 4 : 2));
            for (Joint[] edge : BONES) {
                int a = edge[0].ordinal(), b = edge[1].ordinal();
                if (skeleton.visible(edge[0]) && skeleton.visible(edge[1])) {
                    if (pass == 1) paint.setColor(edge[0].name().startsWith("RIGHT_") ? 0xffffbd87 : 0xff67ffda);
                    canvas.drawLine(xy[2*a], xy[2*a+1], xy[2*b], xy[2*b+1], paint);
                }
            }
            if (pass == 1) paint.setColor(0xffffffff);
            for (int i = 0; i < JOINTS.length; i++) {
                if (skeleton.visible(JOINTS[i])) canvas.drawCircle(xy[2*i], xy[2*i+1], dp * (pass == 0 ? 5 : 3), paint);
            }
        }
        if (outline != null) {
            paint.setStrokeWidth(dp * 2.5f);
            paint.setColor(0xffffffff);
            canvas.drawPoints(outline, paint);
            hand(canvas, leftHand, 0xff67ffda);
            hand(canvas, rightHand, 0xffffbd87);
        }
    }
}
