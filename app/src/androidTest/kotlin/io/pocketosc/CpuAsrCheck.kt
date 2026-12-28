package io.pocketosc

import android.app.Instrumentation
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import io.pocketosc.translation.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Fixed synthesized audio only. Run on the isolated package without a recorder, network or translator. */
internal object CpuAsrCheck {
    @JvmStatic fun run(test: Instrumentation, results: Bundle) = runBlocking {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        val repository = AppComponents.get(app)
        val pcm = loadOfflineBenchmarkAudio(app)
        check(repository[ASR_LITE_COMPONENT].inspect().ready) { "Install Qwen3-ASR-0.6B first" }
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            for (backend in listOf(SpeechBackend.CPU_LITE, SpeechBackend.CPU)) {
                if (backend == SpeechBackend.CPU && !repository[backend.component].inspect().ready) continue
                val engine = QwenRecognizer(repository, owner, backend)
                val key = if (backend == SpeechBackend.CPU_LITE) "cpuLite" else "cpu"
                try {
                    withTimeout(180_000L) { measure(engine, pcm, key, results) }
                } finally {
                    engine.unloadAndWait()
                }
                check(engine.warmState.value == WarmState.COLD)
                // Some Android allocators return large freed buffers asynchronously.
                // Separate that tail from the next model's baseline and from live allocations.
                results.putLong(key + "ReleasedPssKiB", Debug.getPss())
                results.putLong(key + "ReleasedHeapKiB", Debug.getNativeHeapAllocatedSize() / 1024)
                kotlinx.coroutines.delay(350)
                results.putLong(key + "After350PssKiB", Debug.getPss())
                kotlinx.coroutines.delay(1_650)
                results.putLong(key + "After2000PssKiB", Debug.getPss())
                results.putLong(key + "After2000HeapKiB", Debug.getNativeHeapAllocatedSize() / 1024)
            }
        } finally {
            owner.cancel()
        }
    }

    // Five consecutive copies of a synthetic phrase test context length. Count all
    // errors instead of relying on the presence of two words somewhere in the clip.
    private fun repeatedPhraseErrors(text: String): Int {
        fun words(line: String) = Regex("[a-z]+").findAll(line.lowercase()).map { it.value }.toList()
        val expected = words("$OFFLINE_BENCHMARK_REFERENCE ".repeat(5))
        val actual = words(text)
        var prev = IntArray(expected.size + 1) { it }
        for ((i, word) in actual.withIndex()) {
            val row = IntArray(prev.size)
            row[0] = i + 1
            for (j in expected.indices) {
                val edit = if (word == expected[j]) 0 else 1
                row[j + 1] = minOf(row[j] + 1, prev[j + 1] + 1, prev[j] + edit)
            }
            prev = row
        }
        return prev.last()
    }

    suspend fun measure(engine: OfflineRecognizer, pcm: ShortArray, key: String, results: Bundle) {
        val transcripts = mutableListOf<TranslationLine>()
        check(engine.warmState.value == WarmState.COLD)
        results.putLong(key + "BaselinePssKiB", Debug.getPss())
        val result = runOfflineBenchmark(
            Recognizer { audio -> engine.recognize(audio).also { transcripts += it } },
            Translator { _, _ -> error("Unexpected translation during ASR test") },
            BenchmarkRequest.ASR, pcm,
        )
        results.putLong(key + "LoadedPssKiB", Debug.getPss())
        results.putLong("audioMs", checkNotNull(result.audioMs))
        results.putString(key + "RecognitionMs", checkNotNull(result.recognition).roundsMs.toString())
        val line = checkNotNull(result.transcript)
        results.putString(key + "Transcript", line.text)
        check(line.language == "en" && line.text.trimEnd('.').equals(
            OFFLINE_BENCHMARK_REFERENCE.trimEnd('.'), ignoreCase = true,
        )) { "Unexpected fixed-fixture transcript for $key: $line" }
        check(transcripts.size == OFFLINE_BENCHMARK_ROUNDS && transcripts.all { it == line }) {
            "Inconsistent recognition rounds for $key: $transcripts"
        }

        fun segment(samples: ShortArray) = AudioSegment(
            0, 0, 0, samples.size * 1_000L / 16_000, samples, 0, AudioSegment.End.SILENCE,
        )
        val longClip = ShortArray(16 * 16_000)
        repeat(5) { pcm.copyInto(longClip, it * longClip.size / 5) }
        val start = SystemClock.elapsedRealtime()
        val longLine = engine.recognize(segment(longClip))
        results.putLong(key + "LongClipMs", SystemClock.elapsedRealtime() - start)
        results.putLong(key + "LongClipPssKiB", Debug.getPss())
        val errors = repeatedPhraseErrors(longLine.text)
        results.putInt(key + "LongClipWordErrors", errors)
        check(longLine.language == "en" && errors <= 5) {
            "Unexpected 16-second fixture transcript for $key: $longLine"
        }
        check(engine.recognize(segment(pcm)) == line) { "Stale context after long audio for $key" }
        engine.unloadAndWait()
        check(engine.warmState.value == WarmState.COLD)
        engine.warm()
        check(engine.warmState.value == WarmState.READY)
        check(engine.recognize(segment(pcm)) == line) { "Recognition changed after reloading $key" }
    }
}
