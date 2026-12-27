package io.pocketosc.translation

import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.EDITOR_LIMIT
import java.util.regex.Pattern

/** A bounded press has two independent views. The public preview always follows the latest speech. */
internal class DictationText {
    var value = ""
        private set
    var rolled = false
        private set
    private var previous = ""

    fun append(text: String, overlap: Boolean, provisional: Boolean): String {
        val next = if (overlap) removeOverlap(previous, text) else text
        val joined = when {
            next.isEmpty() -> value
            value.isEmpty() -> next
            else -> joinSpeech(value, next)
        }
        val trimmed = recentSpeech(joined, EDITOR_LIMIT)
        if (!provisional) {
            previous = text
            value = trimmed
            if (joined != trimmed) rolled = true
        }
        return trimmed
    }

    fun gap() { previous = "" }
    fun reset() {
        previous = ""
        value = ""
    }
}

private val character = Pattern.compile("\\X")

/** Prefer whole recent sentences. Even an unbroken monologue cannot split a combined character. */
internal fun recentSpeech(text: String, limit: Int = CHAT_LIMIT): String {
    if (text.length <= limit) return text
    val sentences = splitSentences(text)
    var result = ""
    for (sentence in sentences.asReversed()) {
        val joined = if (result.isEmpty()) sentence else joinSpeech(sentence, result)
        if (joined.length > limit) break
        result = joined
    }
    if (result.isNotBlank()) return result
    val matcher = character.matcher(text)
    val earliest = text.length - limit
    while (matcher.find()) {
        if (matcher.start() >= earliest) return text.substring(matcher.start()).trimStart()
    }
    return ""
}
