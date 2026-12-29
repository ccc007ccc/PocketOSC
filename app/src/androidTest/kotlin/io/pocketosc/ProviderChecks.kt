package io.pocketosc

import android.app.Instrumentation
import android.os.Bundle
import android.os.ParcelFileDescriptor
import io.pocketosc.extensions.*
import io.pocketosc.translation.*
import java.net.InetSocketAddress
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Invoked only from the isolated package driver with fresh .check applications and no account. */
internal object ProviderChecks {
    fun run(test: Instrumentation, activity: MainActivity, manifest: ExtensionManifest, client: ExtensionEngine,
            provider: String, results: Bundle) {
        check(provider in setOf("vosk", "baidu", "deepl"))
        val id = "io.pocketosc.extension.$provider"
        check(manifest.packageName == "$id.check" && manifest.id == id)
        launch(test, activity, id)
        runBlocking {
            withTimeout(22_000L) {
                if (provider == "vosk") {
                    val audio = loadOfflineBenchmarkAudio(activity)
                    client.open(RecognitionRequest()).cancel()
                    recognize(client, audio, results)
                } else {
                    // An unconfigured provider must fail promptly and never return placeholder output.
                    withTimeout(5_000) {
                        if (provider == "deepl") {
                            val error = runCatching {
                                client.translate(TranslationRequest("hello", "en", "zh"))
                            }.exceptionOrNull()
                            check(error is ExtensionUnavailableException)
                        } else {
                            val speech = client.open(RecognitionRequest())
                            try {
                                speech.pushAudio(AudioFrame(ByteArray(640)))
                                speech.finish()
                                check(speech.events.first() is RecognitionEvent.Error)
                            } finally { speech.cancel() }
                        }
                    }
                }
            }
        }
    }

    private fun launch(test: Instrumentation, activity: MainActivity, id: String) {
        check(id in setOf("io.pocketosc.extension.vosk", "io.pocketosc.extension.baidu", "io.pocketosc.extension.deepl"))
        val display = checkNotNull(activity.window.decorView.display).displayId
        check(display != 0)
        val launch = "am start -W --display $display -a android.intent.action.MAIN " +
            "-c android.intent.category.LAUNCHER -n $id.check/$id.SettingsActivity"
        val response = ParcelFileDescriptor.AutoCloseInputStream(
            test.uiAutomation.executeShellCommand(launch)
        ).bufferedReader().use { it.readText() }
        check("Status: ok" in response) { response.take(240) }
    }

    fun loopback(test: Instrumentation, activity: MainActivity, port: Int, results: Bundle) {
        require(port in 1024..65535)
        launch(test, activity, "io.pocketosc.extension.vosk")
        val manifest = ExtensionManifest(
            id = "io.pocketosc.extension.vosk", name = "Vosk", version = "1.0.0",
            capabilities = setOf(ExtensionCapability.SPEECH_RECOGNITION), runtimes = setOf(ExtensionRuntime.LAN),
            languages = listOf("en-US"),
        )
        val endpoint = InetSocketAddress("127.0.0.1", port)
        val host = LanExtensionHost("lan:vosk-check", manifest, endpoint, null, manifest.name)
        LanExtensionClient(host).use { client ->
            runBlocking {
                withTimeout(20_000) {
                    client.open(RecognitionRequest()).cancel()
                    recognize(client, loadOfflineBenchmarkAudio(activity), results)
                }
            }
        }
    }

    private suspend fun recognize(client: ExtensionEngine, audio: ShortArray, results: Bundle) = coroutineScope {
        val stream = SpeechStream(1, 0, 0)
        var previews = 0
        val recognition = async {
            ExtensionRecognizerAdapter(client).recognize(stream) {
                if (it.text.isNotBlank() && stream.reason == null) previews++
            }
        }
        try {
            for (index in audio.indices step 320) {
                val frame = audio.copyOfRange(index, minOf(index + 320, audio.size))
                stream.append(frame, index / 16L)
                delay(20)
            }
            stream.finish(AudioSegment.End.SILENCE)
            val line = recognition.await()
            check(line.language == "en") { "Unexpected source language ${line.language}" }
            val text = line.text
            results.putString("transcript", text)
            results.putInt("previews", previews)
            check("blue" in text && "wait" in text && previews > 0) { "Transcript=$text previews=$previews" }
        } finally {
            stream.release()
        }
    }
}
