package io.pocketosc

import android.content.Context
import android.os.Bundle
import io.pocketosc.translation.*
import kotlinx.coroutines.CoroutineScope
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Optional public clips from tools/prepare-speech.py. Retain only lengths and language tags. */
internal object LanguageChecks {
    private val scripts = mapOf(
        "zh" to Regex("[一-鿿]"), "en" to Regex("[a-zA-Z]"), "ja" to Regex("[ぁ-ヿ]"),
        "ko" to Regex("[가-힣]"), "yue" to Regex("[一-鿿]"),
    )

    fun samples(context: Context) = scripts.keys.associateWith { File(context.cacheDir, "sense-$it.pcm") }

    suspend fun run(app: Context, owner: CoroutineScope, results: Bundle, mode: String) {
        val repository = AppComponents.get(app)
        val asr = when (mode) {
            "languagesQnn" -> SpeechBackend.QNN
            "languagesLite" -> SpeechBackend.CPU_LITE
            "languagesFull" -> SpeechBackend.CPU
            "languagesSense" -> SpeechBackend.SENSE_VOICE
            else -> error("Unknown language test mode")
        }
        val accelerator = Accelerator(app, GgufDevice.HEXAGON)
        val engine = when (asr) {
            SpeechBackend.QNN -> QnnRecognizer(app, repository, owner)
            SpeechBackend.SENSE_VOICE -> SenseVoiceRecognizer(repository, owner)
            else -> QwenRecognizer(repository, owner, asr, accelerator)
        }
        val translator = GgufTranslator(repository, owner, TextModel.STANDARD, accelerator)
        val files = samples(app)
        try {
            check(files.values.all { it.isFile }) { "Stage all five public samples first" }
            for ((tag, file) in files) {
                val line = recognize(engine, file, tag, allowChinese = asr != SpeechBackend.SENSE_VOICE)
                val target = if (tag == "en") "zh" else "en"
                val output = translator.translate(line, target)
                check(output.length in 3..1024 && output != line.text && scripts.getValue(target).containsMatchIn(output)) {
                    "Unexpected translation for $tag to $target"
                }
                results.putString("${mode}_$tag", "${line.language} (${line.text.length}) → $target (${output.length})")
            }
        } finally {
            files.values.forEach { it.delete() }
            try { engine.unloadAndWait() } finally { translator.unloadAndWait() }
        }
    }

    suspend fun recognize(engine: Recognizer, file: File, tag: String, allowChinese: Boolean = false): TranslationLine {
        check(file.length() in 800L..16 * 32_000L && file.length() % 2L == 0L) { "Invalid $tag sample" }
        val bytes = file.readBytes()
        val pcm = ShortArray(bytes.size / 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
        val line = engine.recognize(AudioSegment(0, 0, 0, pcm.size / 16L, pcm, 0, AudioSegment.End.SILENCE))
        // Qwen can label Cantonese as Chinese. Record the language actually returned.
        check(line.language == tag || allowChinese && tag == "yue" && line.language == "zh") {
            "$tag sample reported as ${line.language}"
        }
        check(line.text.length in 3..512 && scripts.getValue(tag).containsMatchIn(line.text) && "<|" !in line.text) {
            "Unexpected text for $tag"
        }
        return line
    }
}
