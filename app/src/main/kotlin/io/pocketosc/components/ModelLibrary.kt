package io.pocketosc.components

import io.pocketosc.pose.FACE_MODEL
import io.pocketosc.pose.FaceDevices
import io.pocketosc.pose.GLR_MODEL
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.componentId
import io.pocketosc.translation.SpeechBackend
import io.pocketosc.translation.TextModel
import io.pocketosc.translation.qnnDeviceSoc
import io.pocketosc.translation.qnnArch

/** Tracking's view of the application-wide component library. */
internal class ModelLibrary(private val components: ComponentLibrary) {
    operator fun get(model: PoseModels) = components[model.componentId]
    fun ready(model: PoseModels) = this[model].ready
    val face get() = components[FACE_MODEL]
    val glr get() = components[GLR_MODEL]
    val glrNpu = qnnDeviceSoc?.let(::qnnArch) == 79 &&
        components.runtimes.any { it.id == "qnn" && it.incompatibility.isEmpty() }
    val glrNpuReady get() = glrNpu && components["qnn"].ready
    fun face(enhanced: Boolean) = if (enhanced) glr else face
    fun faceReady(enhanced: Boolean, devices: FaceDevices) =
        face(enhanced).ready && (devices.runtime(enhanced) == null || glrNpuReady)
    val checking get() = glr.phase == Phase.CHECKING || face.phase == Phase.CHECKING || PoseModels.values().any { this[it].phase == Phase.CHECKING }
    val readyMask get() = PoseModels.values().sumOf { if (ready(it)) 1 shl it.ordinal else 0 }
    fun download(model: PoseModels) = components.download(model.componentId)
    fun pause(model: PoseModels) = components.pause(model.componentId)
}

internal fun modelSource(id: String): String? = when (id) {
    GLR_MODEL -> "https://huggingface.co/google/glr-v4"
    FACE_MODEL -> "https://ai.google.dev/edge/mediapipe/solutions/vision/holistic_landmarker"
    GGUF_HTP_RUNTIME -> UpstreamHexagon.source
    PoseModels.FULL.componentId, PoseModels.LITE.componentId ->
        "https://ai.google.dev/edge/mediapipe/solutions/vision/pose_landmarker"
    PoseModels.FIT1.componentId -> "https://huggingface.co/momolesang/InstantHMR"
    else -> SpeechBackend.entries.find { it.component == id }?.source
        ?: TextModel.entries.find { it.component == id }?.source
}
