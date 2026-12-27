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
    @JvmStatic fun run(test: Instrumentation, results: Bundle) = runBlocking {
        val context = test.targetContext
        check(context.packageName == "io.pocketosc.check")
        check(qnnAsrDeviceSupported() && QnnAsrNative.available)
        val repository = AppComponents.get(context)
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cpu = QwenRecognizer(repository, owner)
        val qnn = QnnRecognizer(context, repository, owner)
        val translator = HyTranslator(repository, owner)
        try {
            withTimeout(TimeUnit.MINUTES.toMillis(3)) {
                val pcm = loadOfflineBenchmarkAudio(context)
                val coldCpu = runOfflineBenchmark(cpu, translator, BenchmarkRequest.SPEECH_TRANSLATION, pcm)
                cpu.unloadAndWait()
                translator.unloadAndWait()
                val coldQnn = runOfflineBenchmark(qnn, translator, BenchmarkRequest.SPEECH_TRANSLATION, pcm)
                for ((name, run) in listOf("cpu" to coldCpu, "qnn" to coldQnn)) {
                    val transcript = checkNotNull(run.transcript)
                    check(transcript.language == "en" && listOf("wait", "blue", "portal").all { it in transcript.text.lowercase() }) {
                        "Unexpected fixed-fixture transcript from $name: $transcript"
                    }
                    check(!run.translated.isNullOrBlank())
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
                val warmQnn = runOfflineBenchmark(qnn, translator, BenchmarkRequest.ASR, pcm)
                check(warmQnn.transcript == coldQnn.transcript)
                results.putString("qnnPreheatedRecognitionMs", warmQnn.recognition?.roundsMs.toString())
            }
        } finally {
            qnn.unloadAndWait()
            cpu.unloadAndWait()
            translator.unloadAndWait()
            owner.cancel()
        }
    }
}
