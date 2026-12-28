package io.pocketosc.translation

import io.pocketosc.components.Artifact
import io.pocketosc.components.Component
import io.pocketosc.components.Kind

internal const val MT_COMPONENT = "hy-mt3-1.8b"
internal const val MT_FILE = "Hy-MT3-1.8B-Q4_K_M.gguf"
private const val MT_REPOSITORY = "https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF"
private const val MT_REVISION = "02969629feae5b30a9c084179517a5de188f8862"
internal const val MT_SOURCE = "$MT_REPOSITORY/tree/$MT_REVISION"

internal const val ASR_COMPONENT = "qwen3-asr-1.7b"
internal const val ASR_FILE = "Qwen3-ASR-1.7B-Q8_0.gguf"
internal const val ASR_PROJECTOR = "mmproj-Qwen3-ASR-1.7B-Q8_0.gguf"
private const val ASR_REPOSITORY = "https://huggingface.co/ggml-org/Qwen3-ASR-1.7B-GGUF"
private const val ASR_REVISION = "3b2c29585c2180452ccb14d3b6b58127f352400d"
internal const val ASR_SOURCE = "$ASR_REPOSITORY/tree/$ASR_REVISION"

internal const val ASR_LITE_COMPONENT = "qwen3-asr-0.6b"
internal const val ASR_LITE_FILE = "Qwen3-ASR-0.6B-Q8_0.gguf"
internal const val ASR_LITE_PROJECTOR = "mmproj-Qwen3-ASR-0.6B-Q8_0.gguf"
private const val ASR_LITE_REPOSITORY = "https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF"
private const val ASR_LITE_REVISION = "b98bf4381df3b400b929dcaff0dc83b6dafe221b"
internal const val ASR_LITE_SOURCE = "$ASR_LITE_REPOSITORY/tree/$ASR_LITE_REVISION"

internal const val SENSE_COMPONENT = "sensevoice-small-int8"
internal const val SENSE_FILE = "model.int8.onnx"
internal const val SENSE_TOKENS = "tokens.txt"
private const val SENSE_REPOSITORY =
    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17"
private const val SENSE_REVISION = "2365baeacb507f821a0c8120fcee3d484dba7a07"
internal const val SENSE_SOURCE = "$SENSE_REPOSITORY/tree/$SENSE_REVISION"

/** Independent download roots. Publish and lease the ASR model and its projector as one revision. */
internal fun translationComponents() = listOf(
    Component(MT_COMPONENT, "Hy-MT3-1.8B · Q4", MT_REVISION, Kind.MODEL, listOf(
        Artifact(MT_FILE, 1_348_432_160L,
            "bae6e591103654ff43ef0de7d1492f6e6df1f955505f6bb2cc52e86fc399a942",
            "$MT_REPOSITORY/resolve/$MT_REVISION/$MT_FILE")
    )),
    Component(ASR_COMPONENT, "Qwen3-ASR-1.7B", ASR_REVISION, Kind.MODEL, listOf(
        Artifact(ASR_FILE, 2_165_035_232L,
            "cd5f5ce9d7c9c03ff47d54d7f2726e63a39e61e3001640c5d08b6e4d3aed1e6d",
            "$ASR_REPOSITORY/resolve/$ASR_REVISION/$ASR_FILE"),
        Artifact(ASR_PROJECTOR, 355_709_376L,
            "24eaf9a96fa94fe36ed0c1de68d44cccdb3f2229ee614e5b1b5bab951bc37883",
            "$ASR_REPOSITORY/resolve/$ASR_REVISION/$ASR_PROJECTOR")
    )),
    Component(ASR_LITE_COMPONENT, "Qwen3-ASR-0.6B", ASR_LITE_REVISION, Kind.MODEL, listOf(
        Artifact(ASR_LITE_FILE, 804_749_536L,
            "05c9e10cecb37f6fc0cac0e786195dba82f12c15021f0b8a09473dbf3b6f090d",
            "$ASR_LITE_REPOSITORY/resolve/$ASR_LITE_REVISION/$ASR_LITE_FILE"),
        Artifact(ASR_LITE_PROJECTOR, 214_392_544L,
            "3b5e371a03e7d14bc1b5a66f38ff3c5eec3a99b3f96deb72b3814da9adafb16d",
            "$ASR_LITE_REPOSITORY/resolve/$ASR_LITE_REVISION/$ASR_LITE_PROJECTOR")
    )),
    Component(SENSE_COMPONENT, "SenseVoiceSmall · INT8", SENSE_REVISION, Kind.MODEL, listOf(
        Artifact(SENSE_FILE, 239_233_841L,
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51",
            "$SENSE_REPOSITORY/resolve/$SENSE_REVISION/$SENSE_FILE"),
        Artifact(SENSE_TOKENS, 315_894L,
            "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
            "$SENSE_REPOSITORY/resolve/$SENSE_REVISION/$SENSE_TOKENS")
    ), requires = listOf("onnx"))
)
