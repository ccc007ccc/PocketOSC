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

/** Independent download roots. Publish and lease the ASR model and its projector as one revision. */
internal fun translationComponents() = listOf(
    Component(MT_COMPONENT, "Hy-MT3-1.8B", MT_REVISION, Kind.MODEL, listOf(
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
    ))
)
