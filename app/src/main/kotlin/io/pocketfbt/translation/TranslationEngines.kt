package io.pocketfbt.translation

internal fun interface Recognizer {
    suspend fun recognize(segment: AudioSegment): TranslationLine
}

internal fun interface Translator {
    suspend fun translate(source: TranslationLine, target: String): String
}

internal data class TranslationOptions(
    val targets: List<String> = listOf("en"),
    val showOriginal: Boolean = false,
    val labels: Boolean = false,
) {
    init {
        require(targets.isNotEmpty() && targets.none { it.isBlank() })
        require(targets.distinctBy { it.lowercase() }.size == targets.size)
    }

    /** Apply a UI edit to the latest state. A change from the browser or a preceding
     * tap can arrive before recomposition. Never overwrite an intervening edit. */
    fun applyEdit(shown: TranslationOptions, next: TranslationOptions): TranslationOptions? {
        if (shown == this || next == this) return next
        val languagesChanged = shown.targets != next.targets
        val originalChanged = shown.showOriginal != next.showOriginal
        val labelsChanged = shown.labels != next.labels
        if (languagesChanged && shown.targets != targets ||
            originalChanged && shown.showOriginal != showOriginal ||
            labelsChanged && shown.labels != labels) return null
        return copy(
            targets = if (languagesChanged) next.targets else targets,
            showOriginal = if (originalChanged) next.showOriginal else showOriginal,
            labels = if (labelsChanged) next.labels else labels,
        )
    }
}
