package io.pocketfbt;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.media.MediaMetadataRetriever;
import android.os.Bundle;

import java.io.File;
import java.io.FileInputStream;
import java.util.Locale;
import java.util.Random;

import io.pocketfbt.core.Joint;
import io.pocketfbt.core.Quat;
import io.pocketfbt.core.TrackingFrame;
import io.pocketfbt.pose.PoseEstimator;
import io.pocketfbt.pose.PoseModels;

import static io.pocketfbt.DeviceChecks.require;

/** Repeat a public standing image with fixed subpixel shifts and exposure changes at 30 Hz. */
final class StabilityChecks {
    static void run(Context context, Bundle results) throws Exception {
        try (var stream = new FileInputStream(new File(context.getFilesDir(), "pose_squats.mp4"));
             var video = new MediaMetadataRetriever(); var model = (PoseEstimator.Profiled) PoseModels.FIT1.open(context);
             var session = new TrackingSession(new TrackingSession.Settings(170, "", 9000, 6),
                     error -> { throw new AssertionError(error); })) {
            video.setDataSource(stream.getFD());
            Bitmap still = video.getFrameAtIndex(21);
            Bitmap frame = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(frame);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            Random rand = new Random(8750);
            TrackingFrame last = null;
            int pairs = 0, extras = 0;
            double knees = 0, chest = 0, kneeTurn = 0, chestTurn = 0;
            double hip = 0, foot = 0, angle = 0, yaw = 0, pixels = 0, x = 0, y = 0;
            long[] stageSums = new long[5];
            long frameNanos = 0;
            for (int i = 0; i < 144; i++) {
                canvas.drawColor(0xff000000);
                paint.setAlpha(243 + rand.nextInt(13));
                canvas.drawBitmap(still, rand.nextFloat()*3 - 1.5f, rand.nextFloat()*3 - 1.5f, paint);
                long frameStart = System.nanoTime();
                var observation = model.estimate(frame, (i+1L)*33_333_333, 1200);
                if (i >= 48) {
                    long[] stages = model.timingNanos();
                    for (int j = 0; j < stageSums.length; j++) stageSums[j] += stages[j];
                    frameNanos += System.nanoTime() - frameStart;
                }
                var next = session.process(observation).trackers();
                var mark = observation.get(Joint.LEFT_ANKLE);
                if (next == null || mark == null || next.leftFoot() == null || next.rightFoot() == null) {
                    last = null; continue;
                }
                if (i >= 48 && last != null) {
                    pairs++;
                    if (last.mask() == 63 && next.mask() == 63) {
                        extras++;
                        knees += (sq(next.leftKnee().position().subtract(last.leftKnee().position()).length())
                                + sq(next.rightKnee().position().subtract(last.rightKnee().position()).length())) / 2;
                        chest += sq(next.chest().position().subtract(last.chest().position()).length());
                        kneeTurn += (distance(last.leftKnee().rotation(), next.leftKnee().rotation())
                                + distance(last.rightKnee().rotation(), next.rightKnee().rotation())) / 2;
                        chestTurn += distance(last.chest().rotation(), next.chest().rotation());
                    }
                    hip += sq(next.waist().position().subtract(last.waist().position()).length());
                    foot += (sq(next.leftFoot().position().subtract(last.leftFoot().position()).length())
                            + sq(next.rightFoot().position().subtract(last.rightFoot().position()).length()))/2;
                    angle += (distance(last.leftFoot().rotation(), next.leftFoot().rotation())
                            + distance(last.rightFoot().rotation(), next.rightFoot().rotation()))/2;
                    yaw += distance(last.waist().rotation(), next.waist().rotation());
                    pixels += sq((mark.u()-x)*720) + sq((mark.v()-y)*1280);
                }
                x = mark.u(); y = mark.v(); last = next;
            }
            frame.eraseColor(0xff000000);
            require(model.estimate(frame, 145L*33_333_333, 1200).joints().isEmpty(),
                    "Reused detector box on a blank frame");
            canvas.drawBitmap(still, 0, 0, null);
            require(!model.estimate(frame, 146L*33_333_333, 1200).joints().isEmpty(),
                    "Person was not reacquired after the blank frame");
            frame.eraseColor(0xff888888);
            require(model.estimate(frame, 147L*33_333_333, 1200).joints().isEmpty(),
                    "Crop padding was mistaken for a person on a uniform grey frame");
            frame.recycle(); still.recycle();
            require(pairs >= 90, "Insufficient consecutive standing frames: " + pairs);
            require(extras >= 90, "Insufficient six-tracker standing frames: " + extras);
            results.putString("fitJitter", String.format(Locale.ROOT,
                    "%d pairs RMS waist %.2fmm %.2fdeg feet %.2fmm %.2fdeg raw ankle %.2fpx", pairs,
                    1000*Math.sqrt(hip/pairs), Math.sqrt(yaw/pairs), 1000*Math.sqrt(foot/pairs),
                    Math.sqrt(angle/pairs), Math.sqrt(pixels/pairs)));
            results.putString("moreJitter", String.format(Locale.ROOT,
                    "%d pairs RMS knees %.2fmm %.2fdeg chest %.2fmm %.2fdeg", extras,
                    1000*Math.sqrt(knees/extras), Math.sqrt(kneeTurn/extras),
                    1000*Math.sqrt(chest/extras), Math.sqrt(chestTurn/extras)));
            results.putString("fitStages", String.format(Locale.ROOT,
                    "%d frames avg %.1f ms detector %.1f crop %.1f fit %.1f body %.1f points %.1f",
                    96, frameNanos / 96e6, stageSums[0] / 96e6, stageSums[1] / 96e6,
                    stageSums[2] / 96e6, stageSums[3] / 96e6, stageSums[4] / 96e6));
            require(Math.sqrt(knees/extras) < 0.005 && Math.sqrt(chest/extras) < 0.005,
                    "Additional tracker rest jitter");
            require(Math.sqrt(hip/pairs) < 0.002 && Math.sqrt(angle/pairs) < 0.5,
                    "Fit1 rest jitter regression");
        }
    }

    private static double sq(double v) { return v*v; }
    private static double distance(Quat a, Quat b) {
        double dot = a.x()*b.x() + a.y()*b.y() + a.z()*b.z() + a.w()*b.w();
        return sq(Math.toDegrees(2*Math.acos(Math.min(1, Math.abs(dot)))));
    }
}
