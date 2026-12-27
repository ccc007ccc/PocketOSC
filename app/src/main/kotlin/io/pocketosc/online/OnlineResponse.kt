package io.pocketosc.online

import io.pocketosc.translation.TranslationLine
import org.json.JSONObject
import org.json.JSONTokener

private fun unexpected(): Nothing = failOnline(OnlineError.UNEXPECTED_RESPONSE)

/** Android's platform JSON reader is recursive. Bound nesting even when a service returns malformed JSON. */
internal fun parseResponse(bytes: ByteArray): JSONObject {
    try {
        val value = bytes.decodeToString(throwOnInvalidSequence = true)
        var depth = 0
        var quoted = false
        var escape = false
        for (ch in value) {
            if (quoted) {
                if (escape) escape = false
                else if (ch == '\\') escape = true
                else if (ch == '"') quoted = false
            } else when (ch) {
                '"' -> quoted = true
                '[', '{' -> if (++depth > 48) unexpected()
                ']', '}' -> if (--depth < 0) unexpected()
                // Reject single quotes and comments understood by some permissive readers.
                '\u0000', '\'', '#', '/' -> unexpected()
            }
        }
        if (depth != 0 || quoted || value.trimStart().firstOrNull() != '{') unexpected()
        val reader = JSONTokener(value)
        val root = reader.nextValue() as? JSONObject ?: unexpected()
        if (reader.nextClean() != '\u0000') unexpected()
        if (!root.isNull("error") || root.opt("success") == false) failOnline(OnlineError.REJECTED)
        return root
    } catch (e: OnlineException) {
        throw e
    } catch (_: Exception) {
        // JSON error strings can contain request IDs, authorization material and original text.
        unexpected()
    }
}

internal data class CatalogPage(val models: List<String>, val more: Boolean)

internal fun JSONObject.modelPage(): CatalogPage {
    val output = optJSONObject("output")
    val data = output?.optJSONArray("models") ?: optJSONArray("data") ?: unexpected()
    val ids = buildList {
        for (i in 0 until data.length()) {
            val entry = data.optJSONObject(i) ?: continue
            val id = (entry.opt("id") as? String) ?: (entry.opt("model") as? String) ?: continue
            if (validModel(id)) add(id)
        }
    }
    if (ids.isEmpty() && data.length() != 0) unexpected()
    val more = if (output == null) false else {
        val page = output.optInt("page_no", 1).coerceAtLeast(1)
        val size = output.optInt("page_size", data.length()).coerceAtLeast(1)
        data.length() > 0 && page.toLong() * size < output.optLong("total", 0)
    }
    return CatalogPage(ids, more)
}

internal fun JSONObject.translation(): String = assistantMessage().result("content")

internal fun JSONObject.transcript(api: SpeechApi): TranslationLine {
    val language: String?
    val text: String
    if (api == SpeechApi.QWEN_ASR) {
        val message = assistantMessage()
        text = message.result("content", speech = true)
        language = message.optJSONArray("annotations")?.optJSONObject(0)?.opt("language") as? String
    } else {
        text = result("text", speech = true)
        val languages = optJSONArray("languages")
        language = opt("language") as? String ?: if (languages?.length() == 1)
            languages.optJSONObject(0)?.opt("code") as? String else null
    }
    return TranslationLine(languageTag(language), text)
}

private fun languageTag(language: String?): String = when (val tag = language?.lowercase()?.substringBefore('-')) {
    "chinese", "mandarin" -> "zh"
    "english" -> "en"
    "japanese" -> "ja"
    "korean" -> "ko"
    "cantonese" -> "yue"
    null -> "und"
    else -> tag.takeIf { it.length in 2..3 && it.all { ch -> ch in 'a'..'z' } } ?: "und"
}

private fun JSONObject.assistantMessage(): JSONObject {
    val choice = optJSONArray("choices")?.optJSONObject(0) ?: unexpected()
    if (choice.has("finish_reason") && (choice.opt("finish_reason") as? String) !in listOf("stop", "end_turn")) {
        failOnline(OnlineError.INCOMPLETE)
    }
    val message = choice.optJSONObject("message") ?: unexpected()
    if (!message.isNull("refusal") || !message.isNull("function_call") ||
        (message.optJSONArray("tool_calls")?.length() ?: 0) > 0) failOnline(OnlineError.REJECTED)
    return message
}

// Do not display or publish inline reasoning, model control tokens or partially delimited output.
private val INTERNAL_TAG = Regex("""<\s*/?\s*(?:think(?:ing)?|analysis|reasoning|reflection|thought)\b|<\||<｜""",
    RegexOption.IGNORE_CASE)

private fun JSONObject.result(field: String, speech: Boolean = false): String {
    val text = (opt(field) as? String)?.trim() ?: unexpected()
    if (text.isEmpty() && speech) failOnline(OnlineError.NO_SPEECH)
    if (text.isEmpty() || text.length > 4096 || text.any { it < ' ' && it !in "\n\r\t" } ||
        INTERNAL_TAG.containsMatchIn(text)) failOnline(OnlineError.INCOMPLETE)
    // JSON escapes may produce unmatched surrogate code units despite valid UTF-8 on the wire.
    try {
        text.encodeToByteArray(throwOnInvalidSequence = true)
    } catch (_: Exception) {
        unexpected()
    }
    return text
}
