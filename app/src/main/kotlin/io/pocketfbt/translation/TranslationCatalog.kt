package io.pocketfbt.translation

import io.pocketfbt.components.Artifact
import io.pocketfbt.components.Component
import io.pocketfbt.components.Kind

internal const val MT_COMPONENT = "hy-mt3-1.8b"
internal const val MT_FILE = "Hy-MT3-1.8B-Q4_K_M.gguf"
private const val REPOSITORY = "https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF"
private const val REVISION = "02969629feae5b30a9c084179517a5de188f8862"
internal const val MT_SOURCE = "$REPOSITORY/tree/$REVISION"

/** Text translation only. The app supplies the native engine; no speech model or runtime download. */
internal fun translationComponents() = listOf(
    Component(MT_COMPONENT, "Hy-MT3-1.8B", REVISION, Kind.MODEL, listOf(
        Artifact(MT_FILE, 1_348_432_160L,
            "bae6e591103654ff43ef0de7d1492f6e6df1f955505f6bb2cc52e86fc399a942",
            "$REPOSITORY/resolve/$REVISION/$MT_FILE")
    ))
)
