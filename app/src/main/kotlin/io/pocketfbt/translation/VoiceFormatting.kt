package io.pocketfbt.translation

/** A failed refinement can reuse a translation only if it covers the entire block. */
internal fun completeRefinement(
    targets: List<String>, source: List<TranslationLine>, refined: TranslatedSentence,
    parts: List<TranslatedSentence>,
): TranslatedSentence {
    if (parts.map { it.source } != source) return refined
    val all = targets.mapNotNull { target ->
        refined.translations.firstOrNull { it.language == target } ?: run {
            val translated = parts.map { part ->
                part.translations.firstOrNull { it.language == target }?.text ?: return@mapNotNull null
            }
            TranslationLine(target, translated.reduce(::joinSpeech))
        }
    }
    return refined.copy(translations = all)
}

internal data class FormattedVoice(
    val pages: List<TranslationPage> = emptyList(),
    val rows: List<String> = emptyList(),
    val notice: String = "",
)

/**
 * Keep an untranslated source on the phone, except when the only requested
 * language matches and the user explicitly elected to show the original.
 */
internal fun formatVoice(
    sentences: List<TranslatedSentence>, options: TranslationOptions, caption: RollingVoiceCaption,
): FormattedVoice {
    fun sameLanguage(sentence: TranslatedSentence) =
        options.targets.all { it.equals(sentence.source.language, ignoreCase = true) }
    val ready = sentences.filter { it.translations.isNotEmpty() || options.showOriginal && sameLanguage(it) }
    if (ready.isEmpty()) {
        val notice = if (sentences.all(::sameLanguage))
            "说的已是目标语言。开启「显示原文」可发送同语种字幕。"
        else "没有生成有效译文，本段未发送。"
        return FormattedVoice(notice = notice)
    }
    val missing = sentences.any { part ->
        options.targets.any { target -> !target.equals(part.source.language, ignoreCase = true) &&
            part.translations.none { it.language.equals(target, ignoreCase = true) } }
    }
    return try {
        FormattedVoice(
            PagePlanner.plan(ready, options.showOriginal, options.labels),
            caption.format(ready),
            if (missing) "部分语种未生成译文。" else ""
        )
    } catch (_: IllegalArgumentException) {
        FormattedVoice(notice = "译文包含无法排版的字符，本段未发送。")
    }
}
