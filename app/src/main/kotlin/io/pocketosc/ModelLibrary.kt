package io.pocketosc

import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.componentId
import io.pocketosc.components.Phase

/** Tracking's view of the application-wide component library. */
internal class ModelLibrary(private val components: ComponentLibrary) {
    operator fun get(model: PoseModels) = components[model.componentId]
    fun ready(model: PoseModels) = this[model].ready
    val checking get() = PoseModels.values().any { this[it].phase == Phase.CHECKING }
    val readyMask get() = PoseModels.values().sumOf { if (ready(it)) 1 shl it.ordinal else 0 }
    fun download(model: PoseModels) = components.download(model.componentId)
    fun pause(model: PoseModels) = components.pause(model.componentId)
    fun remove(model: PoseModels) = components.remove(model.componentId)
}
