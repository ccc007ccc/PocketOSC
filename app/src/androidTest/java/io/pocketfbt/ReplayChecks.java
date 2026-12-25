package io.pocketfbt;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.MediaMetadataRetriever;
import android.os.Bundle;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

import io.pocketfbt.pose.PoseModels;
import io.pocketfbt.pose.HmrSupport;

import static io.pocketfbt.DeviceChecks.require;

/** Fixed 5 Hz public clip. Decode and loopback checks are excluded from model timing. */
final class ReplayChecks {
    static void run(Context context, Bundle out) throws Exception {
        File file = new File(context.getFilesDir(), "pose_squats.mp4");
        try (var stream = new FileInputStream(file); var video = new MediaMetadataRetriever()) {
            video.setDataSource(stream.getFD());
            for (var model : PoseModels.available()) check(context, model, video, out);
            if (HmrSupport.ENABLED) compare(context, video, out);
        }
    }

    private static void compare(Context context, MediaMetadataRetriever video, Bundle out) throws Exception {
        int[] frames = {21, 11, 34};
        var reference = new io.pocketfbt.core.Observation[frames.length];
        double maxError = 0, worstPixel = 0;
        int count = 0;
        for (boolean npu : new boolean[]{false, true}) {
            try (var model = HmrSupport.open(context, npu)) {
                for (int k = 0; k < frames.length; k++) {
                    var image = video.getFrameAtIndex(frames[k]);
                    var pose = model.estimate(image, (k+1)*200_000_000L, 1200);
                    if (!image.isRecycled()) image.recycle();
                    if (!npu) { reference[k] = pose; continue; }
                    for (var joint : io.pocketfbt.core.Joint.values()) {
                        var a = reference[k].get(joint);
                        var b = pose.get(joint);
                        if (a == null || b == null) continue;
                        count++;
                        worstPixel = Math.max(worstPixel, Math.hypot(720*(a.u()-b.u()), 1280*(a.v()-b.v())));
                        maxError = Math.max(maxError, a.point().subtract(b.point()).length());
                    }
                }
            }
        }
        out.putString("fitComparison", String.format(Locale.ROOT,
                "%d joints, max relative 3D delta %.1f mm, max pixel delta %.1f", count, 1000*maxError, worstPixel));
        require(count >= 30 && maxError < 0.05 && worstPixel < 15, "Backend comparison exceeded tolerance");
    }

    private static void check(Context context, PoseModels model, MediaMetadataRetriever video,
                              Bundle out) throws Exception {
        var failure = new AtomicReference<String>();
        try (var estimator = model.open(context);
             var socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
             var session = new TrackingSession(new TrackingSession.Settings(170, "127.0.0.1",
                     socket.getLocalPort()), failure::set)) {
            socket.setSoTimeout(1500);
            long[] durations = new long[65], loopback = new long[65];
            int valid = 0, observed = 0, frames = 0;
            double lowest = 3, highest = 0;
            // Repeat one standing frame before replay. The first motion begins too soon to calibrate.
            for (int i = -12; i < 65; i++) {
                Bitmap image = video.getFrameAtIndex(i < 0 ? 21 : i);
                require(image != null && image.getWidth() == 720 && image.getHeight() == 1280, "Unexpected clip");
                long t = SystemClock.elapsedRealtimeNanos();
                var pose = estimator.estimate(image, (i + 13L) * 200_000_000L, 1200);
                if (i >= 0) durations[i] = SystemClock.elapsedRealtimeNanos() - t;
                if (!image.isRecycled()) image.recycle();
                if (i >= 0 && !pose.joints().isEmpty()) observed++;
                var result = session.process(pose);
                if (result.trackers() == null) continue;
                if (frames++ == 0) readPair(socket, "head");
                for (int n = 1; n <= 3; n++) readPair(socket, Integer.toString(n));
                if (i >= 0) {
                    loopback[valid++] = SystemClock.elapsedRealtimeNanos() - t;
                    double y = result.trackers().waist().position().y();
                    highest = Math.max(highest, y);
                    lowest = Math.min(lowest, y);
                }
            }
            Arrays.sort(durations);
            Arrays.sort(loopback, 0, valid);
            if (valid > 0) out.putString("receive_" + model, String.format(Locale.ROOT,
                    "P50=%.1f P95=%.1fms", loopback[(valid-1)/2]/1e6, loopback[(int) Math.ceil(valid*0.95)-1]/1e6));
            String summary = String.format(Locale.ROOT, "observed=%d valid=%d/65 waist=%.2f..%.2fm model P50=%.1f P95=%.1fms",
                    observed, valid, lowest, highest, durations[32]/1e6, durations[61]/1e6);
            out.putString("replay_" + model, summary);
            require(failure.get() == null, failure.get());
            require(valid >= 60 && highest - lowest > 0.15, model + " squat motion missing, " + summary);
            Bitmap blank = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888);
            blank.eraseColor(Color.BLACK);
            var lost = estimator.estimate(blank, 15_600_000_000L, 1200);
            if (!blank.isRecycled()) blank.recycle();
            require(session.process(lost).trackers() == null, "Blank image produced trackers");
            socket.setSoTimeout(120);
            try {
                socket.receive(new DatagramPacket(new byte[128], 128));
                throw new AssertionError("Extra OSC packet");
            } catch (SocketTimeoutException expected) { /* silence */ }
        }
    }

    private static void readPair(DatagramSocket socket, String id) throws Exception {
        for (String part : new String[]{"position", "rotation"}) {
            byte[] bytes = new byte[128];
            var packet = new DatagramPacket(bytes, bytes.length);
            socket.receive(packet);
            String path = "/tracking/trackers/" + id + "/" + part;
            require(path.equals(new String(bytes, 0, path.length(), StandardCharsets.US_ASCII)), "Unexpected OSC address");
            var buf = ByteBuffer.wrap(bytes);
            for (int i = 1; i <= 3; i++) require(Float.isFinite(buf.getFloat(packet.getLength()-4*i)), "Invalid OSC vector");
        }
    }
}
