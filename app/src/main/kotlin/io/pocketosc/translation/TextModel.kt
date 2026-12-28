package io.pocketosc.translation

import io.pocketosc.components.Artifact
import io.pocketosc.components.Component
import io.pocketosc.components.Kind

internal const val MT_LITE_COMPONENT = "hy-mt3-1.8b-q3"
private const val FILE = "Hy-MT3-1.8B-Q3_K_M.gguf"
private const val REPO = "https://huggingface.co/Xylolabs/Hy-MT3-1.8B-GGUF"
private const val REV = "4110d0381c8bd0f9f1d78bc9db3bf0303590de6c"

internal enum class TextModel(val title: String, val component: String, val file: String, val source: String) {
    STANDARD("Q4_K_M", MT_COMPONENT, MT_FILE, MT_SOURCE),
    LIGHT("Q3_K_M", MT_LITE_COMPONENT, FILE, "$REPO/tree/$REV"),
}

internal fun textComponents() = listOf(
    Component(MT_LITE_COMPONENT, "Hy-MT3-1.8B · Q3", REV, Kind.MODEL, listOf(
        Artifact(FILE, 951_022_976L, "3bf69b086fafa36a6b13fd8152ec0c457b76eda257c527fd0f815836650b412c",
            "$REPO/resolve/$REV/$FILE")
    ))
)

/** Tokenize only the fixed control strings as special tokens, never user text. */
internal class TranslationPrompt(val start: String, val text: String, val end: String)

internal fun translationPrompt(source: TranslationLine, target: String): TranslationPrompt {
    require(target in mtLanguages && source.text.isNotBlank() && '\u0000' !in source.text)
    return TranslationPrompt(
        "<｜hy_begin▁of▁sentence｜><｜hy_User｜>",
        "将以下文本翻译为${mtLanguages.getValue(target)}，注意只需要输出翻译后的结果，不要额外解释：\n\n${source.text}",
        "<｜hy_Assistant｜>",
    )
}
