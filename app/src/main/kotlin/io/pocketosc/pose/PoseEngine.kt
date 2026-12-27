package io.pocketosc.pose

import android.content.Context
import io.pocketosc.AppComponents
import io.pocketosc.components.NativeLibraries

/** Only this adapter binds the component API to the pose estimators. No I/O on the UI thread. */
internal object PoseEngine {
    @JvmStatic fun open(context: Context, model: PoseModels, npu: Boolean): PoseEstimator {
        val files = AppComponents.get(context).acquire(model.componentId)
        try {
            NativeLibraries.prepare(files)
            val estimator = when (model) {
                PoseModels.FULL, PoseModels.LITE -> MediaPipePose(context, files.map(model.componentId, model.files.single()))
                PoseModels.FIT1 -> HmrSupport.open(context, files, npu)
            }
            return if (estimator is PoseEstimator.Profiled) object : PoseEstimator.Profiled by estimator {
                override fun close() = try { estimator.close() } finally { files.close() }
            } else object : PoseEstimator by estimator {
                override fun close() = try { estimator.close() } finally { files.close() }
            }
        } catch (failure: Throwable) {
            files.close()
            throw failure
        }
    }
}
