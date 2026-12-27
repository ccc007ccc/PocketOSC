package io.pocketosc.i18n

import io.pocketosc.chat.fields

/**
 * Render backend notices at the display boundary. A phone and its web controller
 * can have different locales while observing the same session. This function is
 * only for application status fields, never editor, transcript, or packet contents.
 * Unknown values and device identifiers must pass through unchanged.
 */
internal fun statusText(value: String, language: String): String {
    if (value.isEmpty() || language == "zh") return value
    val column = when (language.substringBefore('-').substringBefore('_').lowercase()) {
        "en" -> 0
        "ja" -> 1
        "ko" -> 2
        else -> return value
    }
    return StatusText.render(value, column) ?: value
}

private object StatusText {
    private val messages = StatusMessages().apply {
        chatMessages()
        voiceMessages()
        deviceMessages()
    }
    private val downloads = StatusMessages().apply { componentMessages() }
    private const val DRAFT = " 已保留语音草稿。"
    private const val FALLBACK = "，改用"
    private const val SEPARATOR = " · "

    fun render(value: String, column: Int): String? {
        messages.get(value, column)?.let { return it }
        downloads.get(value, column)?.let { return it }
        if (value.endsWith(DRAFT)) {
            val reason = messages.get(value.removeSuffix(DRAFT), column) ?: return null
            return reason + checkNotNull(messages.get(DRAFT, column))
        }
        if (FALLBACK in value) {
            val reason = messages.get(value.substringBefore(FALLBACK), column) ?: return null
            val lens = messages.get(value.substringAfter(FALLBACK), column) ?: return null
            return when (column) {
                0 -> "$reason. Using $lens"
                1 -> "$reason。$lens に切り替えました"
                else -> "$reason. $lens 렌즈로 전환했어요"
            }
        }
        // Component titles can themselves include the separator (e.g. Fit1 · NPU).
        if (SEPARATOR in value) {
            val detail = downloads.get(value.substringAfterLast(SEPARATOR), column) ?: return null
            return value.substringBeforeLast(SEPARATOR) + SEPARATOR + detail
        }
        return null
    }
}

/** Exact notices use a hash lookup. '#' is a positional number in both source and copy. */
internal class StatusMessages {
    private val literals = mutableMapOf<String, Array<String>>()
    private val patterns = mutableListOf<Pair<Regex, Array<String>>>()

    fun text(zh: String, en: String, ja: String, ko: String) {
        if ('#' in zh) {
            val expression = zh.split('#').joinToString("""(\p{Nd}+)""") { Regex.escape(it) }
            pattern(expression, en, ja, ko)
        } else {
            check(literals.put(zh, arrayOf(en, ja, ko)) == null) { "Duplicate notice: $zh" }
        }
    }

    /** Custom fields (host, lens ID, zoom ratio) are captured whole and never reinterpreted. */
    fun pattern(expression: String, en: String, ja: String, ko: String) {
        val regex = Regex(expression)
        val values = arrayOf(en, ja, ko)
        val fields = regex.toPattern().matcher("").groupCount()
        check(values.all { it.count { ch -> ch == '#' } == fields }) { "Wrong field count: $expression" }
        patterns += regex to values
    }

    fun get(value: String, column: Int): String? {
        literals[value]?.let { return it[column] }
        for ((pattern, variants) in patterns) {
            val matched = pattern.matchEntire(value) ?: continue
            var index = 1
            return buildString {
                for (ch in variants[column]) {
                    if (ch == '#') append(matched.groupValues[index++]) else append(ch)
                }
            }
        }
        return null
    }
}
