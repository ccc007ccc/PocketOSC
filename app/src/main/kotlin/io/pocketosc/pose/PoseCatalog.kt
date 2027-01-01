package io.pocketosc.pose

import io.pocketosc.components.Artifact
import io.pocketosc.components.Component
import io.pocketosc.components.Kind

private const val GOOGLE = "https://storage.googleapis.com/mediapipe-models"
private const val FIT = "https://huggingface.co/momolesang/InstantHMR/resolve/fcde80ffe1181c946ef99251484c80083e8faede"

/** The only tracking-specific part of dependency resolution. */
internal const val FACE_MODEL = "face-holistic"
internal const val FACE_LABEL = "MediaPipe Holistic"
internal const val GLR_MODEL = "face-glr"
internal const val GLR_LABEL = "Google GLR v4 Small + Holistic"

internal object PoseCatalog {
    @JvmField val HOLISTIC = Artifact("holistic_landmarker.task", 13_683_609,
        "e2dab61191e2dcd0a15f943d8e3ed1dce13c82dfa597b9dd39f562975a50c3f8",
        "$GOOGLE/holistic_landmarker/holistic_landmarker/float16/1/holistic_landmarker.task")
    @JvmField val GLR = Artifact("glr_head_small_v4.tflite", 33_359_088,
        "3bc19356b095dd4973e9781c771eb0838787f7dc5c3e1544b56c7670d01cb174",
        "https://huggingface.co/google/glr-v4/resolve/e7139c988ea7c1c6f0fc481fc0a5d7198f0f217a/v4_0/tflite/glr_head_small/model.tflite")
    @JvmField val FULL = Artifact("pose_landmarker_full.task", 9_398_198,
        "5134a3aad27a58b93da0088d431f366da362b44e3ccfbe3462b3827a839011b1",
        "$GOOGLE/pose_landmarker/pose_landmarker_full/float16/1/pose_landmarker_full.task")
    @JvmField val LITE = Artifact("pose_landmarker_lite.task", 5_777_746,
        "59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a",
        "$GOOGLE/pose_landmarker/pose_landmarker_lite/float16/1/pose_landmarker_lite.task")
    @JvmField val DETECTOR = Artifact("efficientdet_lite0_fp16.tflite", 7_254_339,
        "4b59100025bea1235a84c1038879a6cccc9f6c49f5e41144e91e74d99e780993",
        "$GOOGLE/object_detector/efficientdet_lite0/float16/1/efficientdet_lite0.tflite")
    @JvmField val FIT1 = Artifact("instanthmr-medium-fit1.onnx", 83_175_072,
        "80ade00315dd38a3579c476a809efa3735374c0e127e9334d9cf05f5cf8a5311",
        "$FIT/instanthmr-medium-fit1.onnx")
    @JvmField val BODY = Artifact("mhr-body.onnx", 12_676_712,
        "eca2224d724f91b9e4f4bd7c86f6eafc74ab59ff0494bfb462e375cd04dac0fb",
        "$FIT/mhr-body.onnx")
}

internal val PoseModels.componentId get() = "pose-" + name.lowercase()

internal val PoseModels.description get() = when (this) {
    PoseModels.FULL -> "均衡 · 推荐首次使用"
    PoseModels.LITE -> "轻量 · 省空间"
    PoseModels.FIT1 -> "姿态质量最佳 · 兼容性较差"
}

internal val PoseModels.hardwareNotice get() = if (this == PoseModels.FIT1)
    "需要高通 HTP V79，已在骁龙 8 Elite（SM8750）上验证。骁龙 8 Gen 3 等较早平台和非高通芯片建议使用 Full 或 Lite。仅限非商业使用。"
else ""

internal val PoseModels.files: List<Artifact> get() = when (this) {
    PoseModels.FULL -> listOf(PoseCatalog.FULL)
    PoseModels.LITE -> listOf(PoseCatalog.LITE)
    PoseModels.FIT1 -> listOf(PoseCatalog.DETECTOR, PoseCatalog.FIT1, PoseCatalog.BODY)
}

internal fun poseComponents() = PoseModels.values().map {
    val fit = it == PoseModels.FIT1
    Component(it.componentId, it.label, if (fit) "1.1" else "1", Kind.MODEL, it.files,
        if (fit) listOf("mediapipe", "qnn") else listOf("mediapipe"))
} + listOf(
    Component(FACE_MODEL, FACE_LABEL, "1", Kind.MODEL, listOf(PoseCatalog.HOLISTIC), listOf("mediapipe")),
    Component(GLR_MODEL, GLR_LABEL, "4.0", Kind.MODEL, listOf(PoseCatalog.GLR),
        listOf(FACE_MODEL)),
)
