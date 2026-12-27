package io.pocketosc

import android.app.Instrumentation
import android.os.Bundle
import android.os.Debug
import io.pocketosc.translation.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Built-in fixture plus optional public sherpa-onnx samples staged in the isolated APK. */
internal object SenseVoiceCheck {
    @JvmStatic fun run(test: Instrumentation, results: Bundle) = runBlocking {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        val repository = AppComponents.get(app)
        val files = listOf("zh", "en", "ja", "ko", "yue").associateWith { File(app.cacheDir, "sense-$it.pcm") }
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val engine = SenseVoiceRecognizer(repository, owner)
        try {
            withTimeout(180_000L) {
                check(repository.catalog.plan(SENSE_COMPONENT).all { repository[it].inspect().ready })
                val pcm = loadOfflineBenchmarkAudio(app)
                CpuAsrCheck.measure(engine, pcm, "senseVoice", results)
                fun segment(samples: ShortArray) = AudioSegment(
                    0, 0, 0, samples.size * 1_000L / 16_000, samples, 0, AudioSegment.End.SILENCE,
                )
                check(engine.recognize(segment(ShortArray(16_000))).text.isBlank())
                check(engine.warmState.value == WarmState.READY)
                if (files.values.any { it.exists() }) {
                    for ((tag, file) in files) {
                        check(file.length() in 800L..16 * 32_000L && file.length() % 2L == 0L) { "Invalid $tag sample" }
                        val bytes = file.readBytes()
                        val samples = ShortArray(bytes.size / 2)
                        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                        val line = engine.recognize(segment(samples))
                        results.putString("senseVoice_$tag", line.language + " · " + line.text.length)
                        check(line.language == tag && line.text.isNotBlank() && "<|" !in line.text) {
                            "Unexpected language or empty transcription for $tag: ${line.language}"
                        }
                    }
                }

                val started = CompletableDeferred<Unit>()
                val long = ShortArray(16 * 16_000) { pcm[it % pcm.size] }
                val pending = launch(Dispatchers.IO) {
                    started.complete(Unit)
                    engine.recognize(segment(long))
                }
                started.await()
                delay(50)
                pending.cancelAndJoin()
                check(engine.warmState.value == WarmState.READY)
                check(engine.recognize(segment(pcm)).text == results.getString("senseVoiceTranscript"))
                results.putString("senseVoiceCancel", if (pending.isCancelled) "cancelled" else "completed")
            }
        } finally {
            files.values.forEach { it.delete() }
            try { engine.unloadAndWait() } finally { owner.cancel() }
        }
        check(engine.warmState.value == WarmState.COLD)
        results.putLong("senseVoiceReleasedPssKiB", Debug.getPss())
    }
}
