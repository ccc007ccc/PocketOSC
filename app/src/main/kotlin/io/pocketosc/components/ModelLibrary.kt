package io.pocketosc.components

import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.componentId
import io.pocketosc.translation.ASR_COMPONENT
import io.pocketosc.translation.ASR_QNN_COMPONENT
import io.pocketosc.translation.ASR_QNN_SOURCE
import io.pocketosc.translation.ASR_SOURCE
import io.pocketosc.translation.MT_COMPONENT
import io.pocketosc.translation.MT_SOURCE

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
    ASR_COMPONENT -> ASR_SOURCE
    ASR_QNN_COMPONENT -> ASR_QNN_SOURCE
    MT_COMPONENT -> MT_SOURCE
    PoseModels.FULL.componentId, PoseModels.LITE.componentId ->
        "https://ai.google.dev/edge/mediapipe/solutions/vision/pose_landmarker"
    PoseModels.FIT1.componentId -> "https://huggingface.co/momolesang/InstantHMR"
    else -> null
}
