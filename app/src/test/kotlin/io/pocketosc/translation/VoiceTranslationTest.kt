package io.pocketosc.translation

import io.pocketosc.chat.Chatbox
import io.pocketosc.network.CaptionConnection
import io.pocketosc.network.OscDevice
import io.pocketosc.network.OscService
import io.pocketosc.network.OscTarget
import io.pocketosc.network.queryGameMuted
import io.pocketosc.online.OnlineException
import io.pocketosc.online.OnlineError
import io.pocketosc.online.notice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class VoiceTranslationTest {
    private class Source : AudioSource {
        @Volatile override var inputSilenced = false
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        val requested = AtomicInteger()
        val clock = AtomicLong()
        val allowOpen = CountDownLatch(1)
        var fallback: AudioFrameClock? = null
        private val frames = LinkedBlockingQueue<ShortArray>()
        private var last = CaptureTime(0, 0)
        override fun open() {
            opened.incrementAndGet()
            check(allowOpen.await(3, TimeUnit.SECONDS))
        }
        override fun close() { closed.incrementAndGet() }
        fun unblock() {
            allowOpen.countDown()
            frames.offer(ShortArray(0))
        }
        override fun read(): ShortArray? {
            requested.incrementAndGet()
            val frame = frames.poll(4, TimeUnit.SECONDS) ?: return null
            val end = clock.addAndGet(Segmenter.FRAME_MS.toLong())
            last = CaptureTime(end - Segmenter.FRAME_MS, end)
            return frame.takeIf { it.isNotEmpty() }
        }
        override fun discardBufferedAudio(earliestMs: Long) { fallback?.discardBufferedAudio(earliestMs) }
        override fun captureTime(readStartedMs: Long): CaptureTime? {
            val clock = fallback ?: return last
            return clock.time(null, readStartedMs, last.endMs)
        }

        suspend fun feed(marker: Int, count: Int) {
            val next = requested.get() + count
            repeat(count) { frames.put(ShortArray(Segmenter.FRAME_SAMPLES) { marker.toShort() }) }
            eventually { requested.get() >= next }
        }
        suspend fun sentence(marker: Int = 1400) {
            feed(marker, 6)
            feed(0, 16)
        }
    }

    private class Session(val scope: CoroutineScope) {
        val source = Source()
        val captions = mutableListOf<String>()
        val invalidated = mutableListOf<Long>()
        lateinit var voice: VoiceTranslation
        suspend fun start(
            recognizer: Recognizer = Recognizer { TranslationLine("zh", "等一下。") },
            translator: Translator = Translator { _, _ -> "One moment." },
            onCaption: (Long, Long, List<String>) -> Unit = { _, _, pages -> captions.addAll(pages) },
            invalidate: (Long) -> Unit = { invalidated.add(it) },
            open: Boolean = true,
            onlineSpeech: Boolean = false,
            onlineText: Boolean = false,
            readGameMute: (suspend () -> Boolean?)? = null,
            options: TranslationOptions = TranslationOptions(),
            onOnlineError: () -> Unit = {},
            onFailure: (String) -> Unit = { error(it) },
        ) {
            voice = VoiceTranslation(scope, source, recognizer, translator, options,
                onCaption, invalidate, source.clock::get, onlineSpeech, onlineText, onOnlineError, onFailure)
            assertEquals(0, source.opened.get())
            voice.start(readGameMute)
            eventually { source.opened.get() == 1 }
            if (open) {
                source.allowOpen.countDown()
                eventually { source.requested.get() > 0 }
            }
        }

        suspend fun close() {
            if (!::voice.isInitialized) return
            voice.stop()
            source.unblock()
            eventually { source.closed.get() == 1 }
            assertFalse(voice.captureReady)
            assertEquals(0f, voice.level)
            assertTrue(voice.pages.isEmpty())
            assertEquals("", voice.stream.text)
            assertEquals("", voice.transcript)
        }
    }

    private fun recording(block: suspend Session.() -> Unit) = runBlocking {
        val session = Session(this)
        try { withTimeout(6_000) { session.block() } }
        finally { session.close() }
    }

    @Test fun systemSilenceCancelsOnlineWorkAndResumesWithoutReopeningOrReplaying() = recording {
        val inputs = mutableListOf<Set<Int>>()
        val cancelled = CompletableDeferred<Unit>()
        start(onlineSpeech = true, onlineText = true, recognizer = Recognizer {
            inputs += it.pcm.map(Short::toInt).toSet()
            if (inputs.size == 1) try { awaitCancellation() } finally { cancelled.complete(Unit) }
            TranslationLine("zh", "等一下。")
        })
        source.sentence(1100)
        eventually { inputs.size == 1 && voice.captureReady }
        source.inputSilenced = true
        source.sentence(1200)
        eventually { voice.inputSilenced && cancelled.isCompleted }
        assertFalse(voice.captureReady)
        assertEquals(0f, voice.level)
        source.sentence(1300)
        assertEquals(1, inputs.size)
        assertTrue(captions.isEmpty())
        source.inputSilenced = false
        source.feed(1400, 1)
        source.sentence(1500)
        eventually { voice.captureReady && captions.isNotEmpty() }
        assertFalse(voice.inputSilenced)
        assertEquals(2, inputs.size)
        assertEquals(setOf(0, 1500), inputs.last())
        assertEquals(1, source.opened.get())
        source.inputSilenced = true
        source.feed(1600, 2)
        eventually { voice.inputSilenced }
        voice.stop()
        assertFalse(voice.inputSilenced)
        assertFalse(voice.captureReady)
    }

    @Test fun systemSilenceDiscardsAnUnpublishedTranslationBeforeItCanReachAnotherLanguage() = recording {
        val calls = mutableListOf<String>()
        val cancelled = CompletableDeferred<Unit>()
        start(onlineSpeech = true, onlineText = true, options = TranslationOptions(listOf("en", "ja")),
            translator = Translator { _, target ->
                calls += target
                if (calls.size == 1) try { awaitCancellation() } finally { cancelled.complete(Unit) }
                if (target == "en") "New." else "新しい。"
            })
        source.sentence()
        eventually { calls.size == 1 && voice.transcript.isNotEmpty() }
        source.inputSilenced = true
        source.feed(1200, 5)
        cancelled.await()
        eventually { voice.inputSilenced && voice.transcript.isEmpty() }
        assertEquals(listOf("en"), calls)
        assertTrue(captions.isEmpty())
        val interrupted = invalidated.single()
        source.inputSilenced = false
        source.feed(1300, 1)
        source.sentence(1600)
        eventually { captions.isNotEmpty() }
        assertEquals(listOf("en", "en", "ja"), calls)
        assertFalse(voice.sendIfCurrent(interrupted, { true }) { error("Obsolete translation") })
        assertEquals(1, source.opened.get())
    }

    @Test fun failedExtensionStopsCaptionsBeforeAnotherTargetCanBeCharged() = recording {
        val failures = mutableListOf<String>()
        var calls = 0
        val engine = object : io.pocketosc.extensions.ExtensionTranslator {
            override suspend fun translate(request: io.pocketosc.extensions.TranslationRequest): Nothing {
                calls++
                throw java.io.IOException("provider details must not escape")
            }
        }
        start(translator = ExtensionTranslatorAdapter(engine), onlineText = true,
            options = TranslationOptions(listOf("en", "ja")), onFailure = { failures += it })
        source.feed(1200, 10)
        source.feed(0, 46)
        eventually { failures.isNotEmpty() }
        assertEquals(listOf(EXTENSION_FAILED), failures)
        assertTrue(captions.isEmpty())
        assertEquals(1, calls)
    }

    @Test fun liveExtensionStartsBeforeSilenceAndOnlyFinalTextCanReachCaptions() = recording {
        val engine = LiveSpeechFixture()
        val translations = mutableListOf<String>()
        start(recognizer = engine.adapter, translator = Translator { source, _ -> translations.add(source.text); "Ready." },
            onlineSpeech = true)
        source.feed(1200, 10)
        eventually { voice.transcript == "临时预览。" && engine.frames.get() == 10 }
        assertTrue(translations.isEmpty())
        assertTrue(captions.isEmpty())
        assertEquals(0, engine.finishes.get())
        source.feed(0, 46)
        eventually { captions.isNotEmpty() }
        assertTrue(translations.isNotEmpty() && translations.all { it == "确认结果。" })
        assertEquals(1, engine.opens.get())
        assertEquals(1, engine.finishes.get())
        assertEquals(16, engine.frames.get())
    }

    @Test fun followGameMicExcludesMutedAudioAndCompletesTheLastPhraseAfterMute() = recording {
        var muted: Boolean? = null
        var polls = 0
        val heard = mutableListOf<Set<Int>>()
        val translations = mutableListOf<String>()
        val finishAsr = CompletableDeferred<Unit>()
        start(readGameMute = { polls++; muted }, onlineSpeech = true, onlineText = true,
            recognizer = Recognizer { segment ->
                heard += segment.pcm.map(Short::toInt).toSet()
                finishAsr.await()
                TranslationLine("zh", "等等。")
            }, translator = Translator { source, _ -> translations += source.text; "Wait." })
        source.sentence(1100)
        muted = true
        eventually { voice.gameMic == GameMic.MUTED }
        source.sentence(1200)
        assertTrue(heard.isEmpty())
        muted = false
        eventually { voice.gameMic == GameMic.OPEN }
        source.feed(1500, 10)
        val before = polls
        eventually { polls > before }
        source.feed(2000, 3) // unconfirmed when the game mutes
        muted = true
        eventually { voice.gameMic == GameMic.MUTED && heard.isNotEmpty() }
        source.sentence(2200)
        finishAsr.complete(Unit)
        eventually { voice.stream.phase == VoiceStreamPhase.FINAL }
        assertEquals(listOf(setOf(1500)), heard)
        assertEquals(listOf("等等。"), translations)
        assertEquals(listOf("Wait."), captions)
        assertTrue(voice.captureReady)
        assertTrue(invalidated.isEmpty())
    }

    @Test fun oscQueryToChatboxSendsOnlyConfirmedAudioAfterRecoveryAndMute() = recording {
        val host = InetAddress.getByName("127.0.0.1") as Inet4Address
        val http = ServerSocket(0, 1, host).apply { soTimeout = 1_500 }
        val osc = DatagramSocket(0, host).apply { soTimeout = 1_500 }
        val target = OscTarget("127.0.0.1", osc.localPort)
        val device = OscDevice("VRChat", target, OscService.QUERY, queryPort = http.localPort)
        val connection = CaptionConnection(muted = { _, port -> queryGameMuted(host, port) {} })
        val delivery = VoiceCaptionDelivery(scope, { generation, text, isLatest ->
            Chatbox.send(InetSocketAddress(host, osc.localPort), text, true, false, connection.bind) {
                voice.sendIfCurrent(generation, isLatest, it)
            }
        }, {}, { error("Loopback caption failed") }, now = source.clock::get, interval = { 0 },
            capturedAt = { voice.captionCapturedAt })
        val heard = mutableListOf<Set<Int>>()
        var value = "true"
        var confirmed = -1L
        try {
            start(readGameMute = {
                val requested = source.clock.get()
                val json = """{"VALUE":[$value]}"""
                val response = scope.async(Dispatchers.IO) {
                    http.accept().use { socket ->
                        socket.soTimeout = 1_000
                        val reader = socket.getInputStream().bufferedReader()
                        assertEquals("GET /avatar/parameters/MuteSelf?VALUE HTTP/1.1", reader.readLine())
                        while (!reader.readLine().isNullOrEmpty()) { /* consume headers */ }
                        socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " +
                            json.length + "\r\n\r\n" + json).toByteArray())
                    }
                }
                val muted = connection.readMuted(target) { listOf(device) }
                response.await()
                if (muted == false) confirmed = requested
                muted
            }, recognizer = Recognizer {
                heard += it.pcm.map(Short::toInt).toSet()
                TranslationLine("zh", "等一下。")
            }, onCaption = delivery::offer, invalidate = delivery::invalidate)
            eventually { voice.gameMic == GameMic.MUTED }
            source.sentence(1100)
            value = "false"
            eventually { voice.gameMic == GameMic.OPEN }
            source.feed(1200, 8)
            eventually { confirmed == source.clock.get() }
            value = "null"
            eventually { voice.gameMic == GameMic.WAITING }
            source.sentence(1300)
            value = "false"
            eventually { voice.gameMic == GameMic.OPEN }
            source.feed(1400, 8)
            eventually { confirmed == source.clock.get() }
            value = "true"
            eventually { voice.gameMic == GameMic.MUTED }
            source.sentence(1500)
            val packet = DatagramPacket(ByteArray(256), 256)
            withContext(Dispatchers.IO) { osc.receive(packet) }
            assertArrayEquals(Chatbox.packet("One moment.", true), packet.data.copyOf(packet.length))
            assertEquals(listOf(setOf(1400)), heard)
            osc.soTimeout = 300
            withContext(Dispatchers.IO) { assertThrows(SocketTimeoutException::class.java) { osc.receive(packet) } }
        } finally {
            voice.stop()
            delivery.stop()
            osc.close()
            http.close()
        }
    }

    @Test fun losingStatusCancelsUnsentWorkAndRequiresFreshSpeech() = recording {
        var muted: Boolean? = false
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var attempts = 0
        start(readGameMute = { muted }, translator = Translator { _, _ ->
            if (++attempts == 1) {
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            }
            "Recovered."
        })
        eventually { voice.gameMic == GameMic.OPEN }
        source.sentence()
        started.await()
        muted = null
        cancelled.await()
        source.sentence()
        assertEquals(GameMic.WAITING, voice.gameMic)
        assertTrue(captions.isEmpty())
        muted = false
        eventually { voice.gameMic == GameMic.OPEN }
        source.sentence()
        eventually { captions.isNotEmpty() }
        assertEquals(listOf("Recovered."), captions)
        assertEquals(2, attempts)
    }

    @Test fun onlineAsrRetriesOnlyTheFailedClipAndRingsOnce() = recording {
        val clips = mutableListOf<AudioSegment>()
        var rings = 0
        start(onlineSpeech = true, onOnlineError = { rings++ }, recognizer = Recognizer { segment ->
            clips += segment
            assertTrue(segment.pcm.any { it.toInt() == 1400 })
            when (clips.size) {
                1 -> throw OnlineException(OnlineError.NETWORK)
                2 -> throw OnlineException(OnlineError.TIMEOUT, 504)
                else -> TranslationLine("zh", "等一下。")
            }
        })
        source.sentence()
        eventually { rings == 1 && voice.status.contains("重试") }
        source.feed(0, 29)
        eventually { voice.stream.phase == VoiceStreamPhase.FINAL }
        assertEquals(3, clips.size)
        assertTrue(clips.all { it === clips.first() && it.pcm.all { value -> value.toInt() == 0 } })
        assertEquals(1, rings)
        assertTrue(voice.captureReady && voice.status.isEmpty())
        assertEquals(listOf("One moment."), captions)
    }

    @Test fun failedOnlineAsrSkipsOneClipAndRecoversWithoutReopeningTheMic() = recording {
        var attempts = 0
        var rings = 0
        start(onlineSpeech = true, onOnlineError = { rings++ }, recognizer = Recognizer {
            if (++attempts <= 3) throw OnlineException(OnlineError.SERVER, 503)
            TranslationLine("zh", "继续。")
        })
        source.sentence()
        eventually { voice.status.contains("跳过这句") }
        assertEquals(3, attempts)
        assertTrue(captions.isEmpty() && voice.captureReady)
        source.sentence()
        eventually { captions.isNotEmpty() }
        assertEquals(4, attempts)
        assertEquals(1, rings)
        assertEquals(1, source.opened.get())
        assertEquals(0, source.closed.get())
    }

    @Test fun translationRetriesOnlyTheFailedLanguageNotCompletedOnes() = recording {
        val targets = mutableListOf<String>()
        var rings = 0
        start(onlineText = true, options = TranslationOptions(listOf("en", "ja")),
            onOnlineError = { rings++ }, translator = Translator { _, target ->
                targets += target
                if (targets.size == 2) throw OnlineException(OnlineError.TIMEOUT)
                if (target == "en") "Wait." else "待って。"
            })
        source.sentence()
        eventually { targets.size == 2 }
        source.feed(0, 29)
        eventually { voice.stream.phase == VoiceStreamPhase.FINAL }
        assertEquals(listOf("en", "ja", "ja"), targets)
        assertEquals(listOf("Wait.\n待って。"), captions)
        assertEquals(1, rings)
    }

    @Test fun failedTranslationIsNotReplayedByNewSpeechOrAClosingRevision() = recording {
        var heard = 0
        val requests = mutableListOf<String>()
        start(onlineText = true, options = TranslationOptions(showOriginal = true), recognizer = Recognizer {
            TranslationLine("zh", if (++heard == 1) "不要发。" else "继续。")
        }, translator = Translator { line, _ ->
            requests += line.text
            if (line.text == "不要发。") throw OnlineException(OnlineError.NETWORK)
            "Continue."
        })
        source.sentence()
        eventually { requests.size == 1 }
        source.sentence()
        source.feed(0, 29)
        eventually { voice.stream.phase == VoiceStreamPhase.FINAL }
        assertEquals(listOf("不要发。", "不要发。", "不要发。", "继续。"), requests)
        assertEquals(listOf("继续。\nContinue."), captions)
        assertTrue(voice.status.isEmpty())
        assertTrue(voice.captureReady)
    }

    @Test fun laterCloudFailureDoesNotResendAnOlderSuccessfulCaption() = recording {
        var heard = 0
        val requests = mutableListOf<String>()
        start(onlineText = true, recognizer = Recognizer {
            TranslationLine("zh", if (++heard == 1) "第一句。" else "第二句。")
        }, translator = Translator { line, _ ->
            requests += line.text
            if (line.text == "第二句。") throw OnlineException(OnlineError.SERVER)
            "First."
        })
        source.sentence()
        eventually { captions.isNotEmpty() }
        val captured = voice.captionCapturedAt
        source.sentence()
        source.feed(0, 29)
        eventually { voice.status.contains("跳过这句") }
        assertEquals(listOf("第一句。", "第二句。", "第二句。", "第二句。"), requests)
        assertEquals(listOf("First."), captions)
        assertEquals(captured, voice.captionCapturedAt)
    }

    @Test fun lostGameMicStatusCancelsTheRetryWithoutAnExtraAlert() = recording {
        var muted: Boolean? = false
        var calls = 0
        var alerts = 0
        start(readGameMute = { muted }, onlineSpeech = true, onOnlineError = { alerts++ },
            recognizer = Recognizer {
                if (++calls == 1) throw OnlineException(OnlineError.TIMEOUT)
                TranslationLine("zh", "等一下。")
            })
        eventually { voice.gameMic == GameMic.OPEN }
        source.sentence()
        eventually { voice.status.contains("重试") }
        muted = null
        eventually { voice.gameMic == GameMic.WAITING }
        delay(400)
        assertEquals(1, calls)
        assertEquals(1, alerts)
        assertTrue(captions.isEmpty())
        muted = false
        eventually { voice.gameMic == GameMic.OPEN }
        source.sentence()
        eventually { captions.size == 1 }
        assertEquals(2, calls)
    }

    @Test fun stoppingDuringBackoffPreventsAnotherUploadAndClearsTheClip() = recording {
        val clips = mutableListOf<AudioSegment>()
        start(onlineSpeech = true, recognizer = Recognizer {
            clips += it
            throw OnlineException(OnlineError.NETWORK)
        })
        source.sentence()
        eventually { voice.status.contains("重试") }
        voice.stop()
        delay(450)
        assertTrue(clips.single().pcm.all { it.toInt() == 0 })
        assertTrue(captions.isEmpty() && voice.status.isEmpty())
    }

    @Test fun manualPriorityCancelsCloudBackoffAndNewAudioStillWorks() = recording {
        val requests = mutableListOf<String>()
        var heard = 0
        start(onlineText = true, recognizer = Recognizer {
            TranslationLine("zh", if (++heard == 1) "旧句。" else "新句。")
        }, translator = Translator { line, _ ->
            requests += line.text
            if (line.text == "旧句。") throw OnlineException(OnlineError.NETWORK)
            "New."
        })
        source.sentence()
        eventually { voice.status.contains("重试") }
        voice.manualPriority()
        source.feed(0, 2)
        source.sentence()
        eventually { captions.isNotEmpty() }
        delay(400)
        assertEquals(listOf("旧句。", "新句。"), requests)
        assertEquals(listOf("New."), captions)
    }

    @Test fun expiredCloudRetryDoesNotExtendCaptureDeadline() = recording {
        var attempts = 0
        start(onlineText = true, translator = Translator { _, _ ->
            if (++attempts == 1) throw OnlineException(OnlineError.TIMEOUT)
            "New."
        })
        source.sentence()
        eventually { voice.status.contains("重试") }
        source.clock.addAndGet(13_000L)
        eventually { voice.status.contains("跳过") }
        assertEquals(1, attempts)
        assertTrue(captions.isEmpty())
        source.sentence()
        eventually { captions.isNotEmpty() }
        assertEquals(2, attempts)
        assertEquals(listOf("New."), captions)
    }

    @Test fun chineseCaptionWithIdentifiedChineseSpeechCanPublishTheOriginalWithoutCallingTranslation() {
        for (show in listOf(true, false)) recording {
            var translations = 0
            start(onlineSpeech = true, onlineText = true,
                options = TranslationOptions(listOf("zh"), showOriginal = show),
                translator = Translator { _, _ -> translations++; "Unexpected" })
            source.sentence()
            eventually { voice.captureReady && (if (show) captions.isNotEmpty() else voice.status.contains("显示原文")) }
            assertEquals(0, translations)
            assertEquals(if (show) listOf("等一下。") else emptyList(), captions)
        }
    }

    @Test fun rejectedRequestsIdentifyTheFailedStageEvenAfterTheTranscriptIsCleared() {
        for (recognition in listOf(true, false)) recording {
            var heard = 0
            var translated = 0
            val stopped = CompletableDeferred<String>()
            val reply = CompletableDeferred<Unit>()
            start(onlineSpeech = true, onlineText = true, options = TranslationOptions(listOf("zh")),
                recognizer = Recognizer {
                    heard++
                    reply.await()
                    if (recognition) throw OnlineException(OnlineError.PARAMETERS, 400)
                    TranslationLine("en", "Hello.")
                }, translator = Translator { _, _ ->
                    translated++
                    throw OnlineException(OnlineError.PARAMETERS, 400)
                }, onFailure = { stopped.complete(it) })
            source.sentence()
            reply.complete(Unit)
            val reason = stopped.await()
            assertTrue(reason, reason.contains(if (recognition) "语音识别" else "文字翻译"))
            assertTrue(reason, reason.contains("HTTP 400"))
            assertEquals(1, heard)
            assertEquals(if (recognition) 0 else 1, translated)
            assertTrue(voice.transcript.isEmpty() && captions.isEmpty())
        }
    }

    @Test fun rateLimitStopsTheCaptureWithoutSendingOrRetrying() = recording {
        var attempts = 0
        val stopped = CompletableDeferred<String>()
        val rateLimit = OnlineException(OnlineError.RATE_LIMIT, 429)
        val reply = CompletableDeferred<Unit>()
        start(onlineText = true, translator = Translator { _, _ ->
            attempts++
            reply.await()
            throw rateLimit
        }, onFailure = { stopped.complete(it) })
        // sentence() waits for the recorder's next read. A terminal response stops that loop.
        source.sentence()
        reply.complete(Unit)
        assertEquals(rateLimit.notice(), stopped.await())
        assertFalse(voice.captureReady)
        assertEquals(1, attempts)
        assertTrue(captions.isEmpty())
    }

    @Test fun queuedAudioCannotStartAnotherCloudRequestAfterAnAuthenticationError() = recording {
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val reported = CompletableDeferred<String>()
        var requests = 0
        start(onlineSpeech = true, recognizer = Recognizer {
            requests++
            started.complete(Unit)
            resume.await()
            throw OnlineException(OnlineError.AUTH, 401)
        }, onFailure = { reported.complete(it) })
        source.sentence()
        started.await()
        source.sentence()
        resume.complete(Unit)
        assertTrue(reported.await().contains("认证"))
        eventually { invalidated.isNotEmpty() }
        assertEquals(1, requests)
        assertTrue(captions.isEmpty())
        assertFalse(voice.captureReady)
    }

    @Test fun closingACloudBlockDoesNotRestartPaidWorkAlreadyInFlight() = recording {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        var heard = 0
        start(onlineText = true, recognizer = Recognizer {
            if (++heard == 1) TranslationLine("zh", "等等。别走。")
            else TranslationLine("zh", "[noise]").also { closed.complete(Unit) }
        }, translator = Translator { line, _ ->
            requests += line.text
            if (line.text == "等等。") {
                started.complete(Unit)
                release.await()
                "Wait."
            } else "Stay."
        })
        source.sentence()
        started.await()
        source.feed(0, 29)
        source.sentence() // Processing this segment proves the preceding silence event reached the worker.
        closed.await()
        release.complete(Unit)
        eventually { voice.stream.phase == VoiceStreamPhase.FINAL }
        assertEquals(listOf("等等。", "别走。"), requests)
        assertEquals(listOf("Wait.\nStay."), captions)
    }

    @Test fun cloudCaptionsDoNotRequestAnExtraPaidParagraphRefinement() = recording {
        val translated = mutableListOf<String>()
        var first = true
        start(onlineText = true, recognizer = Recognizer {
            TranslationLine("zh", if (first) "等一下。" else "别忘了我。").also { first = false }
        }, translator = Translator { source, _ ->
            translated += source.text
            if (translated.size == 1) "Please wait." else "Remember me."
        })
        source.sentence()
        eventually { translated.size == 1 }
        source.sentence()
        eventually { translated.size == 2 }
        source.feed(0, 40)
        eventually { voice.stream.phase == VoiceStreamPhase.FINAL }
        assertEquals(listOf("等一下。", "别忘了我。"), translated)
    }

    @Test fun startAloneSendsRealPacketsAndKeepsListeningPastTwelveSeconds() = recording {
        val loopback = InetAddress.getByName("127.0.0.1")
        val socket = DatagramSocket(0, loopback).apply { soTimeout = 1_500 }
        val destination = InetSocketAddress(loopback, socket.localPort)
        val delivery = VoiceCaptionDelivery(scope, { generation, text, isLatest ->
            Chatbox.send(destination, text, true, false, {}, { voice.sendIfCurrent(generation, isLatest, it) })
        }, {}, { error("Loopback caption failed") }, now = source.clock::get, interval = { 0 },
            capturedAt = { voice.captionCapturedAt }, onDropped = { voice.discardUnsent(it) })
        val heard = mutableListOf<List<Int>>()
        try {
            start(recognizer = Recognizer { audio ->
                heard += audio.pcm.map(Short::toInt).distinct()
                TranslationLine("zh", "等一下。")
            }, translator = Translator { _, _ -> "<|im_start|>assistant One moment.<|im_end|>" },
                onCaption = delivery::offer, invalidate = delivery::invalidate)
            for (marker in listOf(1400, 2200)) {
                source.sentence(marker)
                val packet = DatagramPacket(ByteArray(256), 256)
                withContext(Dispatchers.IO) { socket.receive(packet) }
                assertEquals(listOf("/chatbox/input", ",sTF", "One moment."),
                    String(packet.data, 0, packet.length, Charsets.UTF_8).split(0.toChar()).filter(String::isNotEmpty))
                assertEquals("One moment.", voice.pages.single().text)
                assertEquals(listOf(marker), heard.last().filterNot { it == 0 })
                source.feed(0, 700)
            }
            assertEquals(2, heard.size)
            assertEquals(1, source.opened.get())
            assertEquals(0, source.closed.get())
        } finally { delivery.stop(); socket.close() }
    }

    @Test fun stopDuringOpenClosesSourceWithoutReadingOrPublishing() = recording {
        start(open = false)
        voice.stop()
        source.allowOpen.countDown()
        eventually { source.closed.get() == 1 }
        assertEquals(0, source.requested.get())
        assertTrue(captions.isEmpty())
    }

    @Test fun readyRequiresAnActualFrameEvenIfRecordingOpenedSuccessfully() = recording {
        start()
        delay(180) // Allow more than two UI meter ticks while read() is waiting.
        assertFalse(voice.captureReady)
        source.feed(0, 1)
        eventually { voice.captureReady }
        assertEquals(0f, voice.level)
        assertTrue(captions.isEmpty())
    }

    @Test fun interruptionDropsTheInFlightReadAndBufferedUntimedAudioOnTheSameRecorder() = recording {
        source.fallback = AudioFrameClock(4 * Segmenter.FRAME_SAMPLES)
        val heard = mutableListOf<List<Int>>()
        start(recognizer = Recognizer { audio ->
            heard += audio.pcm.map(Short::toInt).distinct()
            TranslationLine("zh", "新句。")
        })
        source.feed(0, 80)
        eventually { voice.captureReady }
        source.feed(1111, 10)
        voice.manualPriority()
        source.feed(2222, 6) // One read in progress, four buffered frames and one crossing the boundary.
        source.sentence(3333)
        eventually { captions.isNotEmpty() }
        assertEquals(listOf(listOf(3333, 0)), heard)
        assertEquals(1, invalidated.size)
        assertEquals(1, source.opened.get())
        assertEquals(0, source.closed.get())
        assertTrue(voice.captureReady)
    }

    @Test fun stopNeverFlushesTheUnfinishedTail() = recording {
        var recognized = false
        start(recognizer = Recognizer {
            recognized = true
            TranslationLine("zh", "尾句。")
        })
        source.feed(1400, 8)
        eventually { voice.captureReady && voice.level > 0f }
        voice.stop()
        source.unblock()
        eventually { source.closed.get() == 1 }
        assertFalse(recognized)
        assertTrue(captions.isEmpty())
    }

    @Test fun stopCancelsRecognitionAndWipesAudioWhileMoreIsQueued() = recording {
        val received = CompletableDeferred<ShortArray>()
        val cancelled = CompletableDeferred<Unit>()
        start(recognizer = Recognizer {
            received.complete(it.pcm)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        })
        source.sentence()
        val pcm = received.await()
        source.sentence(2200)
        voice.stop()
        cancelled.await()
        eventually { pcm.all { it.toInt() == 0 } }
        assertTrue(captions.isEmpty())
    }

    @Test fun stopCancelsTranslationAndForgetsLocalTranscriptAndMeter() = recording {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        start(Recognizer { TranslationLine("zh", "[noise]等一下。") }, Translator { _, _ ->
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        })
        source.sentence()
        started.await()
        eventually { voice.captureReady && voice.transcript == "等一下。" }
        assertTrue(captions.isEmpty())
        voice.stop()
        assertTrue(voice.transcript.isEmpty())
        assertEquals(0f, voice.level)
        assertFalse(voice.captureReady)
        cancelled.await()
        assertTrue(captions.isEmpty())
    }

    @Test fun manualPriorityCancelsRecognitionAndForgetsTheOldCaption() = recording {
        var calls = 0
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        start(Recognizer {
            when (++calls) {
                1 -> TranslationLine("zh", "旧句。")
                2 -> {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
                else -> TranslationLine("zh", "新句。")
            }
        }, Translator { source, _ -> if (source.text == "旧句。") "Old." else "New." })
        source.sentence()
        eventually { captions == listOf("Old.") }
        source.sentence()
        started.await()
        source.sentence(2000)
        voice.manualPriority()
        cancelled.await()
        eventually { voice.stream.text.isEmpty() && voice.transcript.isEmpty() }
        val old = invalidated.single()
        assertFalse(voice.sendIfCurrent(old, { true }) { error("Stale generation") })
        source.sentence(2200)
        eventually { captions.lastOrNull() == "New." }
        assertEquals(listOf("Old.", "New."), captions)
        assertEquals(3, calls)
        assertEquals(1, source.opened.get())
    }

    @Test fun stopRejectsPreparedPacketsEvenBeforeDeliveryIsCancelled() = recording {
        val queued = CompletableDeferred<Long>()
        val release = CompletableDeferred<Unit>()
        val result = CompletableDeferred<Boolean>()
        val delivery = VoiceCaptionDelivery(scope, { generation, _, isLatest ->
            queued.complete(generation)
            release.await()
            voice.sendIfCurrent(generation, isLatest) { error("Sent after stop") }.also { result.complete(it) }
        }, { error("Unexpected send") }, { error("Unexpected send failure") })
        try {
            start(onCaption = delivery::offer, invalidate = delivery::invalidate)
            source.sentence()
            val generation = queued.await()
            assertTrue(voice.sendIfCurrent(generation, { true }) {})
            voice.stop()
            assertFalse(voice.sendIfCurrent(generation, { true }) { error("Sent after stop") })
            release.complete(Unit)
            assertFalse(result.await())
        } finally { delivery.stop() }
    }

    @Test fun captureLossEndsCurrentGenerationAndClearsOutstandingWork() = recording {
        val reported = CompletableDeferred<String>()
        start(onFailure = { reported.complete(it) })
        source.sentence()
        eventually { captions.isNotEmpty() }
        source.unblock()
        assertTrue(reported.await().contains("中断"))
        eventually { invalidated.size == 1 && voice.pages.isEmpty() }
        assertFalse(voice.sendIfCurrent(invalidated.single(), { true }) { error("Stale send") })
    }

    @Test fun aCancelledRecognitionDoesNotTerminateTheCaptureWorker() = recording {
        var attempts = 0
        start(Recognizer {
            if (++attempts == 1) throw CancellationException("Superseded request")
            TranslationLine("zh", "继续。")
        }, Translator { _, _ -> "Continue." })
        source.sentence()
        source.sentence()
        eventually { voice.pages.singleOrNull()?.text == "Continue." }
        assertEquals(2, attempts)
    }

    @Test fun fullQueueDropsTheBacklogAndContinuesWithoutReopeningTheRecorder() = recording {
        var calls = 0
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        start(recognizer = Recognizer {
            if (++calls == 1) {
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            }
            TranslationLine("zh", "继续。")
        })
        source.sentence()
        started.await()
        repeat(13) { source.sentence() }
        cancelled.await()
        eventually { voice.status.contains("积压") }
        assertTrue(captions.isEmpty())
        source.sentence(2200)
        eventually { captions.isNotEmpty() }
        assertEquals(2, calls)
        assertEquals(1, source.opened.get())
        assertEquals(1, invalidated.size)
    }

    @Test fun fullTranslationQueuePreemptsAnOutdatedDraft() = recording {
        var heard = 0
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        start(Recognizer { TranslationLine("zh", if (++heard == 1) "旧句。" else "新句。") },
            Translator { line, _ ->
                if (line.text == "旧句。") {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
                "New."
            })
        source.sentence()
        started.await()
        source.feed(0, 29)
        repeat(3) {
            source.sentence()
            source.feed(0, 29)
        }
        cancelled.await()
        eventually { captions.isNotEmpty() }
        assertTrue(captions.all { it == "New." })
        assertEquals(4, heard)
        assertTrue(invalidated.isEmpty())
    }

    @Test fun staleRecognitionAndTranslationCannotPublishAndFreshAudioStillWorks() = recording {
        var heard = 0
        var translated = 0
        start(Recognizer {
            if (++heard == 1) source.clock.addAndGet(13_000L)
            TranslationLine("zh", "继续。")
        }, Translator { _, _ ->
            if (++translated == 1) source.clock.addAndGet(13_000L)
            "Continue."
        })
        source.sentence()
        eventually { heard == 1 && voice.status.contains("积压") }
        assertEquals(0, translated)
        source.sentence()
        eventually { translated == 1 && voice.status.contains("积压") }
        assertTrue(captions.isEmpty())
        source.sentence()
        eventually { captions == listOf("Continue.") }
        assertEquals(3, heard)
    }

    @Test fun aRecentSuffixCannotRenewTheExpiredPrefixOfItsContext() = recording {
        var heard = 0
        val translating = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        start(Recognizer { TranslationLine("zh", if (++heard == 1) "旧句。" else "新句。") },
            Translator { line, _ ->
                if (line.text == "旧句。") {
                    translating.complete(Unit)
                    release.await()
                    "Old."
                } else "New."
            })
        source.sentence()
        translating.await()
        source.sentence()
        eventually { voice.transcript == "新句。" }
        // Only the first of the two adjacent captures exceeds the freshness budget.
        source.clock.addAndGet(11_600L)
        release.complete(Unit)
        eventually { captions.isNotEmpty() }
        assertEquals(listOf("New."), captions)
    }

    @Test fun blankRecognitionBreaksOverlapHistoryAcrossHardCuts() = recording {
        var heard = 0
        val translated = mutableListOf<String>()
        start(Recognizer {
            val text = when (++heard) {
                1 -> "先去蓝色通道"
                2 -> "[noise]"
                else -> "蓝色通道左转。"
            }
            TranslationLine("zh", text)
        }, Translator { line, _ -> translated += line.text; "Continue." })
        source.feed(1400, 150 + 140 + 140)
        eventually { heard == 3 && translated.lastOrNull() == "蓝色通道左转。" }
        assertFalse("左转。" in translated)
    }

    @Test fun contextTranslationPreemptsSlowProvisionalWork() = recording {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        start(Recognizer { TranslationLine("zh", "等等。别走。") }, Translator { line, _ ->
            if (line.text == "等等。") {
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            }
            "Wait. Stay."
        })
        source.sentence()
        started.await()
        source.feed(0, 29)
        cancelled.await()
        eventually { voice.stream.phase == VoiceStreamPhase.FINAL }
        assertEquals(listOf("Wait.\nStay."), captions)
    }

    @Test fun discardedPartialCannotReturnInTheSameContextOrInItsFinalRevision() = recording {
        var heard = 0
        val rejected = CompletableDeferred<Unit>()
        start(Recognizer { TranslationLine("zh", if (++heard == 1) "旧句。" else "新句。") },
            Translator { line, _ -> if (line.text == "新句。") "New." else "Old." },
            onCaption = { generation, _, pages ->
                if (pages.single() == "Old.") {
                    voice.discardUnsent(generation)
                    rejected.complete(Unit)
                } else captions.addAll(pages)
            })
        source.sentence()
        rejected.await()
        assertTrue(voice.stream.text.isEmpty())
        source.sentence()
        source.feed(0, 29)
        eventually { voice.stream.phase == VoiceStreamPhase.FINAL }
        assertTrue(captions.isNotEmpty())
        assertTrue(captions.all { it == "New." })
    }

    companion object {
        private suspend fun eventually(predicate: () -> Boolean) = withTimeout(2_500) {
            while (!predicate()) delay(1)
        }
    }
}
