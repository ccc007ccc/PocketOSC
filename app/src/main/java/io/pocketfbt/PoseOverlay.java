package io.pocketfbt;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.OptIn;
import androidx.camera.view.TransformExperimental;
import androidx.camera.view.transform.CoordinateTransform;
import androidx.camera.view.transform.OutputTransform;

import io.pocketfbt.core.Joint;
import io.pocketfbt.core.Observation;

import static io.pocketfbt.core.Joint.*;

/** CameraX applies preview mirroring here. Inference and OSC always use anatomical sides. */
@OptIn(markerClass = TransformExperimental.class)
public final class PoseOverlay extends View {
    private static final Joint[][] BONES = {
            {LEFT_SHOULDER, RIGHT_SHOULDER}, {LEFT_HIP, RIGHT_HIP},
            {LEFT_SHOULDER, LEFT_HIP}, {LEFT_HIP, LEFT_KNEE}, {LEFT_KNEE, LEFT_ANKLE},
            {LEFT_ANKLE, LEFT_HEEL}, {LEFT_HEEL, LEFT_TOE}, {LEFT_TOE, LEFT_ANKLE},
            {RIGHT_SHOULDER, RIGHT_HIP}, {RIGHT_HIP, RIGHT_KNEE}, {RIGHT_KNEE, RIGHT_ANKLE},
            {RIGHT_ANKLE, RIGHT_HEEL}, {RIGHT_HEEL, RIGHT_TOE}, {RIGHT_TOE, RIGHT_ANKLE}
    };
    private static final Joint[] JOINTS = Joint.values();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] xy = new float[JOINTS.length * 2];
    private final boolean[] visible = new boolean[JOINTS.length];
    private final float dp;

    public PoseOverlay(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    void clear() {
        java.util.Arrays.fill(visible, false);
        invalidate();
    }

    void show(Observation pose, OutputTransform input, OutputTransform preview) {
        if (preview == null) { clear(); return; }
        for (Joint joint : JOINTS) {
            int i = joint.ordinal();
            var mark = pose.get(joint);
            visible[i] = mark != null && mark.confidence() >= 0.35 && mark.u() >= 0 && mark.u() <= 1
                    && mark.v() >= 0 && mark.v() <= 1;
            if (!visible[i]) continue;
            xy[i*2] = (float) (mark.u() * pose.width());
            xy[i*2+1] = (float) (mark.v() * pose.height());
        }
        new CoordinateTransform(input, preview).mapPoints(xy);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        for (int pass = 0; pass < 2; pass++) {
            paint.setColor(pass == 0 ? 0x99041518 : 0xff67ffda);
            paint.setStrokeWidth(dp * (pass == 0 ? 4 : 2));
            for (Joint[] edge : BONES) {
                int a = edge[0].ordinal(), b = edge[1].ordinal();
                if (visible[a] && visible[b]) canvas.drawLine(xy[2*a], xy[2*a+1], xy[2*b], xy[2*b+1], paint);
            }
            if (pass == 1) paint.setColor(0xffffffff);
            for (int i = 0; i < visible.length; i++) {
                if (visible[i]) canvas.drawCircle(xy[2*i], xy[2*i+1], dp * (pass == 0 ? 5 : 3), paint);
            }
        }
    }
}
