package io.pocketfbt.pose

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

private const val GOOGLE = "https://storage.googleapis.com/mediapipe-models"
private const val FIT = "https://huggingface.co/momolesang/InstantHMR/resolve/fcde80ffe1181c946ef99251484c80083e8faede"

/** Only data files from this fixed catalog are downloaded. Keep runtimes inside the signed APK. */
internal data class ModelFile(val name: String, val bytes: Long, val sha256: String, val url: String) {
    fun map(context: Context): ByteBuffer = try {
        File(directory(context), name).inputStream().use { input ->
            if (input.channel.size() != bytes) throw IOException(name)
            input.channel.map(FileChannel.MapMode.READ_ONLY, 0, bytes)
        }
    } catch (failure: IOException) {
        throw IllegalStateException("Model unavailable: $name", failure)
    }

    companion object {
        fun directory(context: Context) = File(context.noBackupFilesDir, "models")

        @JvmField val FULL = ModelFile("pose_landmarker_full.task", 9_398_198,
            "5134a3aad27a58b93da0088d431f366da362b44e3ccfbe3462b3827a839011b1",
            "$GOOGLE/pose_landmarker/pose_landmarker_full/float16/1/pose_landmarker_full.task")
        @JvmField val LITE = ModelFile("pose_landmarker_lite.task", 5_777_746,
            "59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a",
            "$GOOGLE/pose_landmarker/pose_landmarker_lite/float16/1/pose_landmarker_lite.task")
        @JvmField val DETECTOR = ModelFile("efficientdet_lite0_fp16.tflite", 7_254_339,
            "4b59100025bea1235a84c1038879a6cccc9f6c49f5e41144e91e74d99e780993",
            "$GOOGLE/object_detector/efficientdet_lite0/float16/1/efficientdet_lite0.tflite")
        @JvmField val FIT1 = ModelFile("instanthmr-medium-fit1.onnx", 83_175_072,
            "80ade00315dd38a3579c476a809efa3735374c0e127e9334d9cf05f5cf8a5311",
            "$FIT/instanthmr-medium-fit1.onnx")
        @JvmField val BODY = ModelFile("mhr-body.onnx", 12_676_712,
            "eca2224d724f91b9e4f4bd7c86f6eafc74ab59ff0494bfb462e375cd04dac0fb",
            "$FIT/mhr-body.onnx")
    }
}

internal val PoseModels.files: List<ModelFile> get() = when (this) {
    PoseModels.FULL -> listOf(ModelFile.FULL)
    PoseModels.LITE -> listOf(ModelFile.LITE)
    PoseModels.FIT1 -> listOf(ModelFile.DETECTOR, ModelFile.FIT1, ModelFile.BODY)
}
