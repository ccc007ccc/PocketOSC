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
}
