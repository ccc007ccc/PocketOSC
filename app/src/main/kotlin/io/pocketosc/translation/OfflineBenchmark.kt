package io.pocketosc.translation

import android.content.Context
import io.pocketosc.R
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToLong

/** Fixed synthesized phrase, 16 kHz, mono, signed PCM16 LE, bundled as a raw resource. */
internal suspend fun loadOfflineBenchmarkAudio(context: Context): ShortArray = withContext(Dispatchers.IO) {
    val bytes = context.resources.openRawResource(R.raw.offline_benchmark_speech).use { it.readBytes() }
    check(bytes.size in 2..16 * 32_000 && bytes.size % 2 == 0)
    ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
}

internal enum class BenchmarkRequest(val label: String, val speech: Boolean, val translation: Boolean) {
    ASR("语音识别", true, false),
    MT("文字翻译", false, true),
    SPEECH_TRANSLATION("语音 → 文字 → 翻译", true, true),
}

internal enum class BenchmarkStep(val label: String) { ASR("语音识别"), MT("文字翻译") }

internal data class BenchmarkProgress(val round: Int, val rounds: Int, val step: BenchmarkStep)

internal data class BenchmarkTimings(val roundsMs: List<Long>) {
    init { require(roundsMs.size == OFFLINE_BENCHMARK_ROUNDS && roundsMs.all { it >= 0 }) }
    val firstMs get() = roundsMs.first()
    val repeatMedianMs get() = roundsMs.drop(1).sorted()[1]
    val repeatMaxMs get() = roundsMs.drop(1).max()
}

internal data class BenchmarkResult(
    val request: BenchmarkRequest,
    val audioMs: Long?,
    val recognition: BenchmarkTimings?,
    val translation: BenchmarkTimings?,
    val total: BenchmarkTimings,
    val transcript: TranslationLine?,
    val translated: String?,
    val recognitionDevice: String? = null,
    val translationDevice: String? = null,
)

internal const val OFFLINE_BENCHMARK_ROUNDS = 4
internal const val OFFLINE_BENCHMARK_REFERENCE = "Please wait for me next to the blue portal."

/** Fixed English-to-Chinese input in all modes. The full path translates actual ASR output. */
internal suspend fun runOfflineBenchmark(
    recognizer: Recognizer,
    translator: Translator,
    request: BenchmarkRequest,
    pcm: ShortArray? = null,
    update: (BenchmarkProgress) -> Unit = {},
    nowNs: () -> Long = System::nanoTime,
): BenchmarkResult {
    require(pcm == null || pcm.size in 1..16 * 16_000)
    val audioMs = if (request.speech) checkNotNull(pcm).size * 1_000L / 16_000 else null
    val fixture = if (audioMs != null) {
        AudioSegment(0, 0, 0, audioMs, checkNotNull(pcm), 0, AudioSegment.End.SILENCE)
    } else null
    val asrTime = mutableListOf<Long>()
    val mtTime = mutableListOf<Long>()
    val totalTime = mutableListOf<Long>()
    var transcript: TranslationLine? = null
    var translated: String? = null
    fun elapsed(since: Long) = ((nowNs() - since) / 1_000_000.0).roundToLong().coerceAtLeast(0)
    repeat(OFFLINE_BENCHMARK_ROUNDS) { index ->
        currentCoroutineContext().ensureActive()
        val round = index + 1
        // Total is measured directly from the first inference to the last. UI dispatch before
        // starting a round is excluded, as are fixture decoding, audio capture and transport.
        update(BenchmarkProgress(round, OFFLINE_BENCHMARK_ROUNDS, if (request.speech) BenchmarkStep.ASR else BenchmarkStep.MT))
        val start = nowNs()
        if (fixture != null) {
            transcript = recognizer.recognize(fixture)
            asrTime += elapsed(start)
        }
        if (request.translation) {
            currentCoroutineContext().ensureActive()
            if (request.speech) update(BenchmarkProgress(round, OFFLINE_BENCHMARK_ROUNDS, BenchmarkStep.MT))
            val translateStart = nowNs()
            val source = transcript ?: TranslationLine("en", OFFLINE_BENCHMARK_REFERENCE)
            translated = translator.translate(source, "zh")
            mtTime += elapsed(translateStart)
        }
        totalTime += elapsed(start)
    }
    return BenchmarkResult(request, audioMs, asrTime.takeIf { it.isNotEmpty() }?.let(::BenchmarkTimings),
        mtTime.takeIf { it.isNotEmpty() }?.let(::BenchmarkTimings), BenchmarkTimings(totalTime), transcript, translated)
}
