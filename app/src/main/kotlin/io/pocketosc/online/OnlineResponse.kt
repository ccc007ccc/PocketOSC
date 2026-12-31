package io.pocketosc.online

import io.pocketosc.network.InvalidJsonResponse
import io.pocketosc.translation.TranslationLine
import io.pocketosc.translation.cleanSenseVoice
import org.json.JSONObject

private fun unexpected(): Nothing = failOnline(OnlineError.UNEXPECTED_RESPONSE)

internal inline fun onlineResponse(read: () -> JSONObject): JSONObject {
    val root = try {
        read()
    } catch (error: InvalidJsonResponse) {
        if (error.incomplete) failOnline(OnlineError.INCOMPLETE) else unexpected()
    }
    if (!root.isNull("error") || root.opt("success") == false) failOnline(OnlineError.REJECTED)
    return root
}

internal data class CatalogPage(val models: List<String>, val more: Boolean)

internal fun JSONObject.modelPage(provider: OnlineProvider): CatalogPage {
    val output = optJSONObject("output")
    val data = output?.optJSONArray("models") ?: optJSONArray("data") ?: unexpected()
    val ids = buildList {
        for (i in 0 until data.length()) {
            val entry = data.optJSONObject(i) ?: continue
            val id = (entry.opt("id") as? String) ?: (entry.opt("model") as? String) ?: continue
            if (provider.validModel(id)) add(id)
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

internal fun JSONObject.transcript(api: SpeechApi, dashScopeAsr: DashScopeAsr? = null, senseVoice: Boolean = false): TranslationLine {
    if (dashScopeAsr == DashScopeAsr.AUDIO_3 || dashScopeAsr == DashScopeAsr.AUDIO_4) {
        if (!isNull("code")) failOnline(OnlineError.REJECTED)
        val output = if (dashScopeAsr == DashScopeAsr.AUDIO_3) optJSONObject("output") ?: unexpected() else this
        // sentence.text is only the last sentence. Publishing it can silently lose earlier words.
        val sentence = output.optJSONObject("sentence")
        if (sentence != null && sentence.has("sentence_end") && sentence.opt("sentence_end") != true)
            failOnline(OnlineError.INCOMPLETE)
        return TranslationLine(languageTag(output.opt("language") as? String), output.result("text", speech = true))
    }
    val language: String?
    val text: String
    if (api == SpeechApi.QWEN_ASR) {
        val message = assistantMessage()
        text = message.result("content", speech = true)
        language = message.optJSONArray("annotations")?.optJSONObject(0)?.opt("language") as? String
    } else {
        text = result("text", speech = true, senseVoice = senseVoice)
        val languages = optJSONArray("languages")
        language = opt("language") as? String ?: if (languages?.length() == 1)
            languages.optJSONObject(0)?.opt("code") as? String else null
    }
    return TranslationLine(languageTag(language), text)
}

/** DashScope reports a short/empty clip as HTTP 400 as well as invalid model parameters.
 * Only these documented cases describe one clip. Never surface or retain provider messages. */
internal fun JSONObject.isEmptyDashScopeAudio(): Boolean {
    val problem = optJSONObject("error") ?: this
    return when (problem.opt("code") as? String) {
        "InvalidFile.AudioLengthError" -> true
        "InvalidParameter" -> problem.opt("message") == "The audio is empty"
        else -> false
    }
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

private fun JSONObject.result(field: String, speech: Boolean = false, senseVoice: Boolean = false): String {
    val raw = (opt(field) as? String)?.trim() ?: unexpected()
    if (raw.length > 4096 || raw.any { it < ' ' && it !in "\n\r\t" }) failOnline(OnlineError.INCOMPLETE)
    // A raw SenseVoice result can include language, event and emotion markers.
    // Keep the usual block on any remaining control or reasoning tokens.
    val text = if (senseVoice && "<|" in raw) cleanSenseVoice(raw) else raw
    if (text.isEmpty() && speech) failOnline(OnlineError.NO_SPEECH)
    if (text.isEmpty() || INTERNAL_TAG.containsMatchIn(text)) failOnline(OnlineError.INCOMPLETE)
    // JSON escapes may produce unmatched surrogate code units despite valid UTF-8 on the wire.
    try {
        text.encodeToByteArray(throwOnInvalidSequence = true)
    } catch (_: Exception) {
        unexpected()
    }
    return text
}
