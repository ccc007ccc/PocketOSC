package io.pocketosc.components

import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.componentId
import io.pocketosc.translation.SpeechBackend
import io.pocketosc.translation.TextModel

/** Tracking's view of the application-wide component library. */
internal class ModelLibrary(private val components: ComponentLibrary) {
    operator fun get(model: PoseModels) = components[model.componentId]
    fun ready(model: PoseModels) = this[model].ready
    val checking get() = PoseModels.values().any { this[it].phase == Phase.CHECKING }
    val readyMask get() = PoseModels.values().sumOf { if (ready(it)) 1 shl it.ordinal else 0 }
    fun download(model: PoseModels) = components.download(model.componentId)
    fun pause(model: PoseModels) = components.pause(model.componentId)
}

internal fun modelSource(id: String): String? = when (id) {
    GGUF_HTP_RUNTIME -> UpstreamHexagon.source
    PoseModels.FULL.componentId, PoseModels.LITE.componentId ->
        "https://ai.google.dev/edge/mediapipe/solutions/vision/pose_landmarker"
    PoseModels.FIT1.componentId -> "https://huggingface.co/momolesang/InstantHMR"
    else -> SpeechBackend.entries.find { it.component == id }?.source
        ?: TextModel.entries.find { it.component == id }?.source
}
