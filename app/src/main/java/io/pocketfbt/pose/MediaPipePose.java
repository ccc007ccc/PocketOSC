package io.pocketfbt.pose;

import android.content.Context;
import android.graphics.Bitmap;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult;

import java.util.EnumMap;

import io.pocketfbt.core.Joint;
import io.pocketfbt.core.Landmark;
import io.pocketfbt.core.Observation;
import io.pocketfbt.core.Vec3;

/** Synchronous VIDEO mode runs on the serial analyzer so CameraX alone drops stale frames. */
public final class MediaPipePose implements PoseEstimator {
    private final PoseLandmarker model;
    private long lastMs = -1;

    public MediaPipePose(Context context, boolean lite) {
        String asset = lite ? "pose_landmarker_lite.task" : "pose_landmarker_full.task";
        BaseOptions base = BaseOptions.builder().setModelAssetPath(asset).build();
        model = PoseLandmarker.createFromOptions(context.getApplicationContext(),
                PoseLandmarker.PoseLandmarkerOptions.builder()
                        .setBaseOptions(base)
                        .setRunningMode(RunningMode.VIDEO)
                        .setNumPoses(1)
                        .setOutputSegmentationMasks(false)
                        .build());
    }

    @Override public Observation estimate(Bitmap image, long timestampNanos, double focalPixels) {
        int width = image.getWidth(), height = image.getHeight();
        long ms = Math.max(lastMs + 1, timestampNanos / 1_000_000L);
        lastMs = ms;
        try (MPImage input = new BitmapImageBuilder(image).build()) {
            PoseLandmarkerResult result = model.detectForVideo(input, ms);
            EnumMap<Joint, Landmark> joints = new EnumMap<>(Joint.class);
            if (!result.landmarks().isEmpty() && !result.worldLandmarks().isEmpty()) {
                var normalized = result.landmarks().get(0);
                var world = result.worldLandmarks().get(0);
                for (Joint joint : Joint.values()) {
                    int index = indexOf(joint);
                    if (index >= normalized.size() || index >= world.size()) continue;
                    var p = normalized.get(index);
                    var w = world.get(index);
                    float confidence = Math.min(p.visibility().orElse(0f), p.presence().orElse(1f));
                    joints.put(joint, new Landmark(p.x(), p.y(), new Vec3(w.x(), w.y(), w.z()), confidence));
                }
            }
            return new Observation(timestampNanos, width, height, focalPixels, joints);
        }
    }

    static int indexOf(Joint joint) {
        return switch (joint) {
            case NOSE -> 0;
            case LEFT_SHOULDER -> 11;
            case RIGHT_SHOULDER -> 12;
            case LEFT_ELBOW -> 13;
            case RIGHT_ELBOW -> 14;
            case LEFT_WRIST -> 15;
            case RIGHT_WRIST -> 16;
            case LEFT_HIP -> 23;
            case RIGHT_HIP -> 24;
            case LEFT_KNEE -> 25;
            case RIGHT_KNEE -> 26;
            case LEFT_ANKLE -> 27;
            case RIGHT_ANKLE -> 28;
            case LEFT_HEEL -> 29;
            case RIGHT_HEEL -> 30;
            case LEFT_TOE -> 31;
            case RIGHT_TOE -> 32;
        };
    }

    @Override public void close() { model.close(); }
}
