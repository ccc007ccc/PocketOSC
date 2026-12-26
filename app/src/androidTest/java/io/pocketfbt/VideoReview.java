package io.pocketfbt;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.graphics.Bitmap;
import android.os.Bundle;

import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;

import io.pocketfbt.core.Joint;
import io.pocketfbt.core.Observation;
import io.pocketfbt.pose.PoseEstimator;
import io.pocketfbt.pose.PoseModels;
import io.pocketfbt.solve.PoseSolver.CalibrationHint;

/** Explicit offline evaluation only. The source is a framed stream of upright JPEGs and capture times. */
final class VideoReview {
    static void run(Context context, Bundle result, PoseModels model, int stance, int stride) throws Exception {
        DeviceChecks.require(stride > 0 && (stance < 0 || stance % stride == 0), "Invalid stride or skipped stance");
        int sourceIndex = 0;
        File base = context.getFilesDir();
        int count = 0, detected = 0, feet = 0, headless = 0, hips = 0, valid = 0;
        int knees = 0, chest = 0, both = 0;
        var waiting = new EnumMap<CalibrationHint, Integer>(CalibrationHint.class);
        double bestProgress = 0;
        int calibratedAt = -1, overBudget = 0, decoded = 0;
        long[] stages = new long[5];
        var view = new Skeleton();
        List<Observation> observations = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        var joints = Joint.values();
        try (var in = new DataInputStream(new BufferedInputStream(new FileInputStream(new File(base, "review.bin"))));
             var out = new BufferedWriter(new FileWriter(new File(base, "review.tsv")));
             var estimator = model.open(context);
             var session = new TrackingSession(new TrackingSession.Settings(170, "", 9000, 6),
                     error -> { throw new AssertionError(error); })) {
            for (Joint joint : joints) out.write("\t" + joint.name());
            out.newLine();
            byte[] buffer = new byte[1024 * 1024];
            while (true) {
                long time = in.readLong();
                if (time < 0) break;
                int size = in.readInt();
                DeviceChecks.require(size > 0 && size < 12*1024*1024, "Invalid frame size");
                if (size > buffer.length) buffer = new byte[size];
                in.readFully(buffer, 0, size);
                if (sourceIndex++ % stride != 0) continue;
                Bitmap frame = BitmapFactory.decodeByteArray(buffer, 0, size);
                DeviceChecks.require(frame != null, "Could not decode frame " + count);
                long start = System.nanoTime();
                var pose = estimator.estimate(frame, time + 1_200_000_000L,
                        1.05 * Math.hypot(frame.getWidth(), frame.getHeight()));
                if (count >= 12) {
                    long elapsed = System.nanoTime() - start;
                    times.add(elapsed);
                    if (elapsed > 33_333_333L) overBudget++;
                    if (estimator instanceof PoseEstimator.Profiled profiled) {
                        long[] sample = profiled.timingNanos();
                        if (sample[3] > 0) decoded++;
                        for (int i = 0; i < stages.length; i++) stages[i] += sample[i];
                    }
                }
                if (stance >= 0) observations.add(pose);
                if (!frame.isRecycled()) frame.recycle();
                view.update(pose);
                var tracking = session.process(pose);
                bestProgress = Math.max(bestProgress, tracking.progress());
                if (!tracking.calibrated()) waiting.merge(tracking.hint(), 1, Integer::sum);
                else if (calibratedAt < 0) calibratedAt = sourceIndex - 1;
                var output = tracking.trackers();
                if (output != null) {
                    valid++;
                    if (output.leftKnee() != null && output.rightKnee() != null) knees++;
                    if (output.chest() != null) chest++;
                    if ((output.mask() & 31) == 31) both++;
                }
                if (!pose.joints().isEmpty()) detected++;
                if (view.visible(Joint.LEFT_HIP) && view.visible(Joint.RIGHT_HIP)) {
                    hips++;
                    if (view.visible(Joint.LEFT_ANKLE) && view.visible(Joint.RIGHT_ANKLE)) {
                        feet++;
                        if (!view.visible(Joint.NOSE)) headless++;
                    }
                }
                out.write(Long.toString(time));
                for (Joint joint : joints) {
                    out.write('\t');
                    if (view.visible(joint)) out.write(view.x(joint) + "," + view.y(joint));
                }
                out.newLine();
                if (++count % 180 == 0) out.flush();
            }
        }
        if (!times.isEmpty()) {
            Collections.sort(times);
            int n = times.size();
            result.putString("estimate", String.format(Locale.ROOT, "n=%d P50=%.1f P95=%.1fms over33ms=%d", n,
                    times.get((n-1)/2)/1e6, times.get((95*n-1)/100)/1e6, overBudget));
            if (decoded > 0) {
                double ms = n * 1e6;
                result.putString("stages", String.format(Locale.ROOT,
                        "decoded=%d avg/frame ms detector=%.1f crop=%.1f fit=%.1f body=%.1f points=%.1f",
                        decoded, stages[0]/ms, stages[1]/ms, stages[2]/ms, stages[3]/ms, stages[4]/ms));
            }
        }
        result.putString("calibration", "firstSourceFrame=" + calibratedAt + " maxProgress="
                + Math.round(100 * bestProgress) + "% waiting=" + waiting);
        if (stance >= 0) simulate(result, observations, stance, stride);
        result.putString("video", model + " frames=" + count + " detected=" + detected + " hips=" + hips
                + " hipsAndAnkles=" + feet + " noNoseWithAnkles=" + headless + " naturalTracking=" + valid
                + " knees=" + knees + " chest=" + chest + " five=" + both);
    }

    // Report an explicit repeated-frame calibration separately from the unmodified timeline.
    private static void simulate(Bundle result, List<Observation> observations, int stance, int stride) {
        DeviceChecks.require(stance / stride < observations.size(), "Missing stance frame");
        var seed = observations.get(stance / stride);
        var solver = new io.pocketfbt.solve.PoseSolver(1.70, 6);
        for (int i = 0; i < 12; i++) {
            solver.update(new Observation(i*100_000_000L, seed.width(), seed.height(), seed.focalPixels(), seed.joints()));
        }
        if (!solver.calibrated()) {
            result.putString("simulated", "Stance frame " + stance + " unsuitable for calibration");
            return;
        }
        int waist = 0, feet = 0, five = 0, six = 0;
        for (var observation : observations) {
            var frame = solver.update(observation);
            if (frame == null) continue;
            waist++;
            if ((frame.mask() & 7) == 7) feet++;
            if ((frame.mask() & 31) == 31) five++;
            if (frame.mask() == 63) six++;
        }
        result.putString("simulated", "repeatedStance=" + stance + " waist=" + waist
                + " waistAndFeet=" + feet + " five=" + five + " six=" + six);
    }

    static void headless(Context context, Bundle result) throws Exception {
        try (var input = new FileInputStream(new File(context.getFilesDir(), "pose_squats.mp4"));
             var video = new MediaMetadataRetriever()) {
            video.setDataSource(input.getFD());
            for (var model : PoseModels.available()) {
                try (var estimator = model.open(context)) {
                    for (int mode = 0; mode < 2; mode++) {
                        try (var session = new TrackingSession(new TrackingSession.Settings(170, "", 9000),
                                error -> { throw new AssertionError(error); })) {
                            int ready = 0, body = 0;
                            for (int i = 0; i < 30; i++) {
                                Bitmap src = video.getFrameAtIndex(21);
                                Bitmap pic = mode == 1 && i < 15 ? src : Bitmap.createBitmap(src, 0, 307, 720, 973);
                                var pose = estimator.estimate(pic, ((mode * 50L) + i + 1)*100_000_000L, 1200);
                                if (!pic.isRecycled()) pic.recycle();
                                if (!src.isRecycled()) src.recycle();
                                var frame = session.process(pose).trackers();
                                if (i >= 15 && frame != null) {
                                    ready++;
                                    if (frame.leftFoot() != null && frame.rightFoot() != null) body++;
                                }
                            }
                            result.putString("nohead_" + model + (mode == 0 ? "_cold" : "_after"),
                                    "waist=" + ready + "/15 feet=" + body + "/15");
                        }
                    }
                }
            }
        }
    }
}
