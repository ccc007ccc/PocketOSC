package io.pocketosc.pose

import android.content.Context
import android.os.Build
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.holisticlandmarker.HolisticLandmarker
import io.pocketosc.BuildConfig
import io.pocketosc.components.ComponentFiles
import java.io.File

/** Open the chosen delegate directly. The private GPU cache holds compiled programs only. */
internal object HolisticSession {
    fun open(context: Context, files: ComponentFiles, device: FaceDevice): HolisticLandmarker {
        val delegate = when (device) {
            FaceDevice.CPU -> Delegate.CPU
            FaceDevice.GPU -> Delegate.GPU
            FaceDevice.NPU -> error("Holistic does not support NPU")
        }
        val base = BaseOptions.builder().setModelAssetBuffer(files.map(FACE_MODEL, PoseCatalog.HOLISTIC))
            .setDelegate(delegate)
        if (delegate == Delegate.GPU) {
            val versions = files.runtimes.filter { it.id == "mediapipe" || it.id == "litert" }
            val key = listOf(Build.FINGERPRINT, BuildConfig.VERSION_CODE, PoseCatalog.HOLISTIC.digest,
                versions.joinToString { it.revision }).joinToString("|")
            val dir = File(context.codeCacheDir, "mp-holistic")
            if (dir.isDirectory || dir.mkdirs()) base.setDelegateOptions(BaseOptions.DelegateOptions.GpuOptions.builder()
                .setSerializedModelDir(dir.path).setModelToken("h" + key.hashCode().toUInt()).build())
        }
        val options = HolisticLandmarker.HolisticLandmarkerOptions.builder()
            .setBaseOptions(base.build()).setRunningMode(RunningMode.VIDEO)
            .setOutputPoseSegmentationMasks(false).setOutputFaceBlendshapes(true).build()
        return HolisticLandmarker.createFromOptions(context.applicationContext, options)
    }
}
