package io.pocketosc

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import io.pocketosc.translation.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Same fixed PCM in both backends. Does not start an activity, recorder, or network session. */
internal object QnnAsrCheck {
    private val reference = TranslationLine("en", OFFLINE_BENCHMARK_REFERENCE)
    private const val EXPECTED_TRANSLATION = "请在蓝色传送门旁等我。"

    private suspend fun benchmark(
        recognizer: Recognizer, translator: Translator, pcm: ShortArray,
        request: BenchmarkRequest = BenchmarkRequest.SPEECH_TRANSLATION,
    ): BenchmarkResult {
        // Save each round and check outside the timed work. A later good result
        // must not mask a different first answer or stale output after warmup.
        val transcripts = mutableListOf<TranslationLine>()
        val translations = mutableListOf<String>()
        val result = runOfflineBenchmark(
            Recognizer { audio -> recognizer.recognize(audio).also { transcripts += it } },
            Translator { line, target -> translator.translate(line, target).also { translations += it } },
            request, pcm,
        )
        check(transcripts.size == OFFLINE_BENCHMARK_ROUNDS && transcripts.all { it == reference }) {
            "Unexpected fixed-fixture recognition rounds: $transcripts"
        }
        if (request.translation) {
            check(translations.size == OFFLINE_BENCHMARK_ROUNDS && translations.all { it == EXPECTED_TRANSLATION }) {
                "Unexpected fixed-fixture translation rounds: $translations"
            }
        }
        return result
    }

    private suspend fun checkLongClip(recognizer: Recognizer, pcm: ShortArray): Long {
        fun segment(samples: ShortArray) = AudioSegment(
            0, 0, 0, samples.size * 1_000L / 16_000, samples, 0, AudioSegment.End.SILENCE,
        )
        // Exercise the full input limit, including both eight-second encoder windows.
        val longClip = ShortArray(16 * 16_000)
        repeat(5) { pcm.copyInto(longClip, it * longClip.size / 5) }
        val start = SystemClock.elapsedRealtime()
        val line = recognizer.recognize(segment(longClip))
        val elapsed = SystemClock.elapsedRealtime() - start
        check(line.language == "en" && line.text.contains("blue portal", ignoreCase = true)) {
            "Unexpected 16-second fixture transcript: $line"
        }
        check(recognizer.recognize(segment(pcm)) == reference) { "Recognition changed after a long clip" }
        return elapsed
    }

    @JvmStatic fun run(test: Instrumentation, results: Bundle) = runBlocking {
        val context = test.targetContext
        check(context.packageName == "io.pocketosc.check")
        check(qnnAsrDeviceSupported() && QnnAsrNative.available)
        val repository = AppComponents.get(context)
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cpu = QwenRecognizer(repository, owner)
        val qnn = QnnRecognizer(context, repository, owner)
        val translator = GgufTranslator(repository, owner)
        try {
            withTimeout(TimeUnit.MINUTES.toMillis(3)) {
                val pcm = loadOfflineBenchmarkAudio(context)
                val coldCpu = benchmark(cpu, translator, pcm)
                cpu.unloadAndWait()
                translator.unloadAndWait()
                val coldQnn = benchmark(qnn, translator, pcm)
                for ((name, run) in listOf("cpu" to coldCpu, "qnn" to coldQnn)) {
                    val transcript = checkNotNull(run.transcript)
                    results.putString(name + "RecognitionMs", run.recognition?.roundsMs.toString())
                    results.putString(name + "TranslationMs", run.translation?.roundsMs.toString())
                    results.putString(name + "EndToEndMs", run.total.roundsMs.toString())
                    results.putString(name + "Transcript", transcript.text)
                    results.putString(name + "Translation", run.translated)
                    results.putLong("audioMs", checkNotNull(run.audioMs))
                }
                qnn.unloadAndWait()
                check(qnn.warmState.value == WarmState.COLD)
                val start = SystemClock.elapsedRealtime()
                qnn.warm()
                results.putLong("qnnPreheatMs", SystemClock.elapsedRealtime() - start)
                check(qnn.warmState.value == WarmState.READY)
                val warmQnn = benchmark(qnn, translator, pcm, BenchmarkRequest.ASR)
                results.putString("qnnPreheatedRecognitionMs", warmQnn.recognition?.roundsMs.toString())

                // Keep these extra checks out of the original benchmark order and timings.
                results.putLong("qnnLongClipMs", checkLongClip(qnn, pcm))
                qnn.unloadAndWait()
                val english = translator.translate(TranslationLine("zh", "今天是星期三。"), "en")
                check(english.contains("Wednesday", ignoreCase = true)) { "Unexpected reverse translation: $english" }
                check(translator.translate(reference, "zh") == EXPECTED_TRANSLATION)
                translator.unloadAndWait()
                cpu.warm()
                results.putLong("cpuLongClipMs", checkLongClip(cpu, pcm))
            }
        } finally {
            qnn.unloadAndWait()
            cpu.unloadAndWait()
            translator.unloadAndWait()
            owner.cancel()
        }
    }
}
