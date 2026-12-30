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
            withTimeout(40_000L) {
                if (provider == "vosk") {
                    val audio = loadOfflineBenchmarkAudio(activity)
                    try {
                        client.open(RecognitionRequest()).cancel()
                        recognize(client, audio, results)
                        checkCapture(client, audio, results)
                    } finally {
                        audio.fill(0)
                    }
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

    /** Real VAD and both capture workers, with no hardware microphone, OSC target or provider account. */
    private suspend fun checkCapture(client: ExtensionEngine, pcm: ShortArray, results: Bundle) =
        withContext(Dispatchers.Main) {
            val source = VoiceDeviceCheck.FixtureSource(pcm)
            val recognizer = ExtensionRecognizerAdapter(client)
            val dictation = VoiceDictation(source, recognizer, live = false)
            try {
                dictation.start(this)
                withTimeout(12_000) {
                    while (dictation.stage == VoiceDictation.Stage.STARTING) delay(15)
                    check(dictation.stage == VoiceDictation.Stage.RECORDING)
                    source.play()
                    var preview = false
                    while (dictation.stable.isBlank() && dictation.busy) {
                        if (dictation.partial.isNotBlank()) preview = true
                        delay(15)
                    }
                    check(preview && dictation.stable.isNotEmpty()) { "No live preview before final text" }
                    while (source.position.get() < pcm.size) delay(15)
                    dictation.finish()
                    while (dictation.busy) delay(15)
                    check(!dictation.incomplete && "blue" in dictation.original && source.closes.get() == 1)
                    results.putString("dictation", dictation.original)
                }
            } finally {
                dictation.cancel()
            }

            val feed = VoiceDeviceCheck.FixtureSource(pcm)
            val requests = mutableListOf<Pair<TranslationLine, String>>()
            val captions = mutableListOf<String>()
            var failure: String? = null
            val run = VoiceTranslation(this, feed, recognizer, Translator { line, target ->
                requests += line to target
                "已处理"
            }, TranslationOptions(listOf("en", "zh")), onlineText = true,
                onCaption = { _, _, pages -> captions.addAll(pages) }, onFailure = { failure = it })
            try {
                run.start()
                withTimeout(12_000) {
                    while (!run.captureReady && failure == null) delay(20)
                    check(failure == null)
                    feed.play()
                    while (run.stream.phase != VoiceStreamPhase.FINAL && failure == null) delay(20)
                    check(failure == null && captions.any { "已处理" in it })
                    check(requests.isNotEmpty() && requests.all { it.first.language == "en" && it.second == "zh" })
                    check(requests.any { "blue" in it.first.text })
                    check(requests.distinct().size == requests.size)
                    results.putInt("translatedFinals", requests.size)
                }
            } finally {
                run.stop()
            }
            withTimeout(2_000) { while (feed.closes.get() != 1) delay(20) }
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
