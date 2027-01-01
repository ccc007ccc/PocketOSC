package io.pocketosc.pose

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.vision.holisticlandmarker.HolisticLandmarker
import com.google.mediapipe.tasks.vision.holisticlandmarker.HolisticLandmarkerResult
import io.pocketosc.AppComponents
import io.pocketosc.components.ComponentFiles
import io.pocketosc.components.NativeLibraries
import io.pocketosc.core.*
import io.pocketosc.solve.FaceSolver
import io.pocketosc.solve.PoseSolver.Smoothing
import java.util.EnumMap

/** Screen points are for the phone overlay only. Never retain the input bitmap. */
internal class FaceAnalysis(
    val pose: Observation, val controls: FaceFrame,
    val outline: FloatArray, val left: FloatArray, val right: FloatArray,
    val backend: String,
)

internal class HolisticEngine private constructor(
    private val files: ComponentFiles, private val model: HolisticLandmarker,
    private val detail: GlrEngine?, private val backend: String,
) : AutoCloseable {
    private val solver = FaceSolver()
    private var lastMs = -1L

    companion object {
        private val outline = intArrayOf(10, 109, 67, 127, 234, 172, 136, 152, 365, 397, 454,
            356, 297, 338, 33, 159, 133, 145, 263, 386, 362, 374, 1, 61, 13, 291, 14, 78, 308)

        @JvmStatic @JvmOverloads
        fun open(context: Context, enhanced: Boolean = false, devices: FaceDevices = FaceDevices()): HolisticEngine {
            val files = AppComponents.get(context).acquire(if (enhanced) GLR_MODEL else FACE_MODEL, devices.runtime(enhanced))
            var detail: GlrEngine? = null
            try {
                NativeLibraries.prepare(files) { it == "litert" || it == "mediapipe" }
                if (enhanced) detail = GlrEngine(GlrRuntime(files, devices.glr))
                val label = "Holistic · ${devices.holistic}" + if (enhanced) "  ·  GLR · ${devices.glr}" else ""
                return HolisticEngine(files, HolisticSession.open(context, files, devices.holistic), detail, label)
            } catch (failure: Throwable) {
                try { detail?.close() } finally { files.close() }
                throw failure
            }
        }
    }

    fun estimate(image: Bitmap, timestamp: Long, focal: Double, smoothing: Smoothing): FaceAnalysis {
        val width = image.width
        val height = image.height
        lastMs = maxOf(lastMs + 1, timestamp / 1_000_000L)
        // Keep the MPImage alive until the second model has taken its crop.
        return BitmapImageBuilder(image).build().use {
            val result = model.detectForVideo(it, lastMs)
            solve(result, image, timestamp, width, height, focal, smoothing)
        }
    }

    private fun solve(result: HolisticLandmarkerResult, image: Bitmap, timestamp: Long, width: Int,
                      height: Int, focal: Double, smoothing: Smoothing): FaceAnalysis {
        val body = EnumMap<Joint, Landmark>(Joint::class.java)
        for (joint in Joint.values()) {
            val index = MediaPipePose.indexOf(joint)
            if (index > 16) continue
            val p = result.poseLandmarks().getOrNull(index) ?: continue
            val v = result.poseWorldLandmarks().getOrNull(index) ?: continue
            body[joint] = Landmark(p.x().toDouble(), p.y().toDouble(),
                Vec3(v.x().toDouble(), v.y().toDouble(), v.z().toDouble()),
                minOf(p.visibility().orElse(0f), p.presence().orElse(1f)).toDouble())
        }
        val pose = Observation(timestamp, width, height, focal, body)
        val blend = result.faceBlendshapes().orElse(emptyList()).associate { it.categoryName() to it.score() }
        val face = result.faceLandmarks()
        val points = Array(face.size) { i ->
            val p = face[i]
            Vec3(p.x().toDouble() * width, p.y().toDouble() * height, p.z().toDouble() * width)
        }
        fun world(data: List<com.google.mediapipe.tasks.components.containers.Landmark>) =
            Array(data.size) { i -> data[i].let { Vec3(it.x().toDouble(), it.y().toDouble(), it.z().toDouble()) } }
        fun screen(data: List<NormalizedLandmark>) = FloatArray(2 * data.size) { i ->
            val p = data[i / 2]
            if (i % 2 == 0) p.x() * width else p.y() * height
        }
        val controls = solver.solve(pose, blend, points, world(result.leftHandWorldLandmarks()),
            world(result.rightHandWorldLandmarks()), smoothing, detail?.estimate(image, points))
        return FaceAnalysis(pose, controls, screen(outline.asList().mapNotNull { face.getOrNull(it) }),
            screen(result.leftHandLandmarks()), screen(result.rightHandLandmarks()),
            backend)
    }

    override fun close() {
        try { model.close() } finally {
            try { detail?.close() } finally { files.close() }
        }
    }
}
