package io.pocketosc;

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
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

import io.pocketosc.core.Observation;
import io.pocketosc.core.TrackerSelection;
import io.pocketosc.pose.PoseModels;
import io.pocketosc.pose.PoseEngine;

import static io.pocketosc.DeviceChecks.require;

/** Fixed 5 Hz public clip. Decode and loopback checks are excluded from model timing. */
final class ReplayChecks {
    /** Verify the public fixture again on the device, before decoding or using any frame. */
    static MediaMetadataRetriever publicClip(Context context) throws Exception {
        require("io.pocketosc.check".equals(context.getPackageName()), "Use the isolated test package");
        try (var stream = new FileInputStream(new File(context.getFilesDir(), "pose_squats.mp4"))) {
            require(stream.getChannel().size() == 508341, "Expected the TensorFlow.js pose_squats clip");
            var sha = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[16384];
            for (int n; (n = stream.read(buffer)) != -1; ) sha.update(buffer, 0, n);
            var hash = new StringBuilder();
            for (byte b : sha.digest()) hash.append(String.format(Locale.ROOT, "%02x", b & 255));
            require(hash.toString().equals("ea9151e447b301985d5d65666551ef863b369a2e0f3a71ddd58abef2e722f96a"),
                    "Unexpected replay input. Run tools/prepare-replay.sh");
            stream.getChannel().position(0);
            var video = new MediaMetadataRetriever();
            try {
                video.setDataSource(stream.getFD());
                return video;
            } catch (Exception error) {
                video.release();
                throw error;
            }
        }
    }

    static void run(Context context, Bundle out) throws Exception {
        try (var video = publicClip(context)) {
            for (var model : PoseModels.values()) check(context, model, video, out);
            compare(context, video, out);
        }
    }

    private static void compare(Context context, MediaMetadataRetriever video, Bundle out) throws Exception {
        int[] frames = {21, 11, 34};
        var reference = new io.pocketosc.core.Observation[frames.length];
        double maxError = 0, worstPixel = 0;
        int count = 0;
        for (boolean npu : new boolean[]{false, true}) {
            try (var model = PoseEngine.open(context, PoseModels.FIT1, npu)) {
                for (int k = 0; k < frames.length; k++) {
                    var image = video.getFrameAtIndex(frames[k]);
                    var pose = model.estimate(image, (k+1)*200_000_000L, 1200);
                    if (!image.isRecycled()) image.recycle();
                    if (!npu) { reference[k] = pose; continue; }
                    for (var joint : io.pocketosc.core.Joint.values()) {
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
                     socket.getLocalPort(), 6), failure::set)) {
            socket.setSoTimeout(1500);
            long[] durations = new long[65], loopback = new long[65];
            int valid = 0, observed = 0, frames = 0, knees = 0, chest = 0;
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
                require(result.trackers().leftFoot() != null && result.trackers().rightFoot() != null,
                        model + " lost feet on full-body clip at " + i);
                for (int n = 1; n <= 6; n++) {
                    if (result.trackers().tracker(n) != null) readPair(socket, Integer.toString(n));
                }
                if (i >= 0) {
                    loopback[valid++] = SystemClock.elapsedRealtimeNanos() - t;
                    if (result.trackers().leftKnee() != null && result.trackers().rightKnee() != null) knees++;
                    if (result.trackers().chest() != null) chest++;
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
            out.putString("replay_" + model, summary + " knees=" + knees + " chest=" + chest);
            require(knees >= 50 && chest >= 50, model + " missing new trackers");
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

    /** Replay the exact same observations through different masks, then verify each UDP datagram. */
    static void selections(Context context, Bundle out) throws Exception {
        try (var video = publicClip(context)) {
            for (var model : PoseModels.values()) {
                Observation[] poses = new Observation[77];
                try (var estimator = model.open(context)) {
                    for (int i = 0; i < poses.length; i++) {
                        Bitmap image = video.getFrameAtIndex(i < 12 ? 21 : i - 12);
                        poses[i] = estimator.estimate(image, (i + 1L) * 200_000_000L, 1200);
                        if (!image.isRecycled()) image.recycle();
                    }
                }
                for (int mask : new int[]{1, 64, 132, 192, TrackerSelection.ALL}) {
                    var failure = new AtomicReference<String>();
                    try (var socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
                         var session = new TrackingSession(new TrackingSession.Settings(170, "127.0.0.1",
                                 socket.getLocalPort(), new TrackerSelection(mask)), failure::set)) {
                        socket.setSoTimeout(1500);
                        boolean aligned = false;
                        int complete = 0, received = 0, union = 0;
                        for (int i = 0; i < poses.length; i++) {
                            var frame = session.process(poses[i]).trackers();
                            if (frame == null) continue;
                            if (!aligned) {
                                readPair(socket, "head");
                                aligned = true;
                            }
                            require((frame.mask() & ~mask) == 0, "Unselected tracker produced by " + model);
                            for (int id = 1; id <= 8; id++) {
                                if (frame.tracker(id) == null) continue;
                                readPair(socket, Integer.toString(id));
                                if (i >= 12) received++;
                            }
                            if (i >= 12) {
                                if (frame.mask() == mask) complete++;
                                union |= frame.mask();
                            }
                        }
                        out.putString(model.name() + "_" + mask, "complete=" + complete + "/65 pairs=" + received);
                        require(union == mask && complete > 0 && failure.get() == null,
                                model + " mask " + mask + " received " + union + " " + failure.get());
                        socket.setSoTimeout(120);
                        try {
                            socket.receive(new DatagramPacket(new byte[128], 128));
                            throw new AssertionError("Unexpected extra tracker packet");
                        } catch (SocketTimeoutException expected) { /* silence */ }
                    }
                }
            }
        }
    }

    static void partial(Context context, Bundle out) throws Exception {
        try (var video = publicClip(context)) {
            for (var model : PoseModels.values()) {
                try (var estimator = model.open(context);
                     var socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
                     var session = new TrackingSession(new TrackingSession.Settings(170, "127.0.0.1",
                             socket.getLocalPort()), error -> { throw new AssertionError(error); })) {
                    socket.setSoTimeout(1200);
                    int partial = 0, full = 0, frames = 0;
                    for (int i = 0; i < 40; i++) {
                        Bitmap source = video.getFrameAtIndex(21);
                        Bitmap image = i < 30 ? Bitmap.createBitmap(source, 0, 0, 720, 800) : source;
                        var pose = estimator.estimate(image, (i+1L)*100_000_000, 1200);
                        if (!image.isRecycled()) image.recycle();
                        if (!source.isRecycled()) source.recycle();
                        var result = session.process(pose);
                        var f = result.trackers();
                        if (f == null) continue;
                        if (frames++ == 0) readPair(socket, "head");
                        readPair(socket, "1");
                        if (f.leftFoot() != null) readPair(socket, "2");
                        if (f.rightFoot() != null) readPair(socket, "3");
                        if (f.leftKnee() != null) readPair(socket, "4");
                        if (f.rightKnee() != null) readPair(socket, "5");
                        if (i < 30 && result.estimatedFloor() && f.leftFoot() == null && f.rightFoot() == null) partial++;
                        if (i >= 30 && f.leftFoot() != null && f.rightFoot() != null) full++;
                    }
                    out.putString("partial_" + model, "waist=" + partial + "/20 recovered=" + full + "/10");
                    require(partial >= 16 && full >= 6, model + " cropped calibration or recovery failed");
                }
            }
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
