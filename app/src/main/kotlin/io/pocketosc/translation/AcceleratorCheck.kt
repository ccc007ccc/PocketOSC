package io.pocketosc.translation

import android.content.Context
import kotlinx.coroutines.withTimeout

/** Exercise a known local sentence. Device enumeration and successful model loading
 * alone cannot detect drivers which silently return unrelated or repeated tokens. */
internal object AcceleratorCheck {
    fun transcriptSupported(text: String): Boolean {
        val words = Regex("[a-z]+").findAll(text.lowercase()).map { it.value }.toList()
        return words.size in 6..13 && words.toSet().size >= words.size - 1 &&
            words.indexOf("wait") >= 0 && words.indexOf("blue") > words.indexOf("wait") &&
            words.indexOf("portal") > words.indexOf("blue")
    }

    fun translationSupported(text: String): Boolean =
        text.length in 5..35 && text.count { it == '蓝' } == 1 &&
            ("门" in text || "入口" in text) && text.count { it == '等' } == 1

    suspend fun speech(app: Context, recognizer: Recognizer) = withTimeout(90_000) {
        val samples = loadOfflineBenchmarkAudio(app)
        val segment = AudioSegment(0, 0, 0, samples.size / 16L, samples, 0, AudioSegment.End.SILENCE)
        check(transcriptSupported(recognizer.recognize(segment).text)) { "Unexpected speech sample" }
    }

    suspend fun text(translator: Translator) = withTimeout(90_000) {
        val source = TranslationLine("en", OFFLINE_BENCHMARK_REFERENCE)
        check(translationSupported(translator.translate(source, "zh"))) { "Unexpected translation sample" }
    }
}
