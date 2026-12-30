package io.pocketosc

import android.os.Bundle
import android.os.SystemClock
import io.pocketosc.extensions.*
import io.pocketosc.translation.*
import java.net.InetSocketAddress
import java.net.Inet4Address
import java.net.InetAddress
import io.pocketosc.extension.lan.SpeechServer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Invoked only from the isolated package driver with fresh .check applications and no account. */
internal object ProviderChecks {
    private data class Sample(val pcm: ShortArray, val language: String, val words: List<String>) {
        val source = language.substringBefore('-')
        val target = if (source == "en") "zh" else "en"
    }

    private suspend fun sample(activity: MainActivity, provider: String): Sample = when (provider) {
        "vosk" -> Sample(loadOfflineBenchmarkAudio(activity), "en-US", listOf("blue", "wait"))
        "wetype", "vosk-cn" -> withContext(Dispatchers.IO) {
            val file = activity.cacheDir.resolve("mandarin.pcm")
            require(file.length() in 32_000L..320_000L && file.length() % 2 == 0L)
            val bytes = file.readBytes()
            try {
                val pcm = ShortArray(bytes.size / 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                Sample(pcm, "zh-CN", listOf("你好", "语音识别"))
            } finally { bytes.fill(0) }
        }
        else -> error("Unknown offline extension")
    }

    fun run(activity: MainActivity, manifest: ExtensionManifest, client: ExtensionEngine,
            provider: String, results: Bundle) {
        check(provider in setOf("vosk", "wetype", "baidu", "deepl"))
        val id = "io.pocketosc.extension.$provider"
        check(manifest.id == id)
        runBlocking {
            withTimeout(70_000L) {
                if (provider == "vosk" || provider == "wetype") {
                    val audio = sample(activity, provider)
                    try {
                        client.open(RecognitionRequest()).cancel()
                        recognize(client, audio, results)
                        checkCapture(client, audio, results)
                        loopback(manifest, client, audio, results)
                    } finally {
                        audio.pcm.fill(0)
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

    fun checkChinese(activity: MainActivity, client: ExtensionEngine, results: Bundle) = runBlocking {
        val audio = sample(activity, "vosk-cn")
        try { withTimeout(20_000) { recognize(client, audio, results) } } finally { audio.pcm.fill(0) }
    }

    fun share(activity: MainActivity, record: ExtensionRecord, provider: String, results: Bundle) = runBlocking {
        withContext(Dispatchers.Main) {
            val session = activity.tools
            val packages = session.extensionPackages
            val sharing = session.extensionSharing
            val discovery = LanExtensionDiscovery(activity, this) {}
            val instance = checkNotNull(packages.state(record.routeId)).installed.instance
            val audio = sample(activity, provider)
            try {
                sharing.start(packages, record)
                withTimeout(15_000) {
                    while (sharing.address.isBlank()) {
                        check(sharing.active) { "Unable to register sharing service" }
                        delay(50)
                    }
                }
                check(session.ongoing)
                packages.remove(record).join()
                check(packages.notice == InstallationNotice.SHARED && packages.available(record))
                discovery.start()
                val device = withTimeout(15_000) {
                    androidx.compose.runtime.snapshotFlow { discovery.devices.firstOrNull { peer ->
                        peer.routeId == "lan:${record.routeId}@$instance" &&
                            "${peer.endpoint.address.hostAddress}:${peer.endpoint.port}" == sharing.address
                    } }.first { it != null }!!
                }
                results.putBoolean("discovered", true)
                check(device.manifest.languages == listOf(audio.language))
                val notifications = activity.getSystemService(android.app.NotificationManager::class.java)
                check(notifications.activeNotifications.any { it.id == 41 })
                val network = activity.getSystemService(android.net.ConnectivityManager::class.java)
                LanExtensionClient(device, network).use { guest ->
                    withTimeout(20_000) { recognize(guest, audio, results) }
                    val pending = guest.open(RecognitionRequest())
                    try {
                        pending.pushAudio(AudioFrame(ByteArray(640)))
                        sharing.stop()
                        check(withTimeout(5_000) { pending.events.first() } is RecognitionEvent.Error)
                    } finally { pending.cancel() }
                }
                check(!sharing.active)
            } finally {
                discovery.stop()
                sharing.stop()
                audio.pcm.fill(0)
            }
        }
    }

    private suspend fun loopback(manifest: ExtensionManifest, client: ExtensionEngine, audio: Sample, results: Bundle) {
        val address = InetAddress.getByName("127.0.0.1") as Inet4Address
        val server = SpeechServer(manifest.id, ExtensionSpeechRelay(client, audio.language), address, 8)
        server.use {
            it.start { server.close() }
            val peer = LanExtensionHost("lan:loopback", manifest.copy(languages = listOf(audio.language)),
                InetSocketAddress(address, server.port), null, manifest.name)
            LanExtensionClient(peer).use { guest ->
                withTimeout(20_000) {
                    guest.open(RecognitionRequest()).cancel()
                    val local = results.getString("transcript")
                    val remote = Bundle()
                    recognize(guest, audio, remote)
                    check(local == remote.getString("transcript"))
                    results.putInt("lanPreviews", remote.getInt("previews"))
                    results.putLong("lanFirstDraftMs", remote.getLong("firstDraftMs"))
                }
            }
        }
    }

    /** Real VAD and both capture workers, with no hardware microphone, OSC target or provider account. */
    private suspend fun checkCapture(client: ExtensionEngine, sample: Sample, results: Bundle) =
        withContext(Dispatchers.Main) {
            val pcm = sample.pcm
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
                    check(!dictation.incomplete && sample.words.all { it in dictation.original } && source.closes.get() == 1) {
                        "Unexpected segmented dictation: ${dictation.original}"
                    }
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
            }, TranslationOptions(listOf(sample.source, sample.target)), onlineText = true,
                onCaption = { _, _, pages -> captions.addAll(pages) }, onFailure = { failure = it })
            try {
                run.start()
                withTimeout(12_000) {
                    while (!run.captureReady && failure == null) delay(20)
                    check(failure == null)
                    feed.play()
                    while (run.stream.phase != VoiceStreamPhase.FINAL && failure == null) delay(20)
                    check(failure == null && captions.any { "已处理" in it })
                    check(requests.isNotEmpty() && requests.all { it.first.language == sample.source && it.second == sample.target })
                    check(requests.any { request -> sample.words.all { it in request.first.text } })
                    check(requests.distinct().size == requests.size)
                    results.putInt("translatedFinals", requests.size)
                }
            } finally {
                run.stop()
            }
            withTimeout(2_000) { while (feed.closes.get() != 1) delay(20) }
        }

    private suspend fun recognize(client: ExtensionEngine, sample: Sample, results: Bundle) = coroutineScope {
        val audio = sample.pcm
        val stream = SpeechStream(1, 0, 0)
        val started = SystemClock.elapsedRealtime()
        fun elapsed() = SystemClock.elapsedRealtime() - started
        var firstDraft: Long? = null
        var previews = 0
        val recognition = async {
            ExtensionRecognizerAdapter(client).recognize(stream) {
                if (it.text.isNotBlank()) {
                    if (firstDraft == null) firstDraft = elapsed()
                    if (stream.reason == null) previews++
                }
            }
        }
        try {
            for (index in audio.indices step 320) {
                val frame = audio.copyOfRange(index, minOf(index + 320, audio.size))
                stream.append(frame, index / 16L)
                delay(20)
            }
            results.putLong("captureMs", elapsed())
            stream.finish(AudioSegment.End.SILENCE)
            val line = recognition.await()
            results.putLong("finalMs", elapsed())
            results.putLong("firstDraftMs", firstDraft ?: -1L)
            check(line.language == sample.source) { "Unexpected source language ${line.language}" }
            val text = line.text
            results.putString("transcript", text)
            results.putInt("previews", previews)
            check(sample.words.all { it in text } && previews > 0) { "Transcript=$text previews=$previews" }
        } finally {
            stream.release()
        }
    }
}
