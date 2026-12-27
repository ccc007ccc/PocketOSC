package io.pocketfbt.translation

import io.pocketfbt.Chatbox
import io.pocketfbt.VoiceCaptionDelivery
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VoiceTranslationTest {
    private class Source : AudioSource {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        val requested = AtomicInteger()
        val allowOpen = CountDownLatch(1)
        private val frames = LinkedBlockingQueue<ShortArray>()
        override fun open() {
            opened.incrementAndGet()
            check(allowOpen.await(3, TimeUnit.SECONDS))
        }
        override fun close() { closed.incrementAndGet() }
        override fun read(): ShortArray? {
            requested.incrementAndGet()
            return frames.poll(1, TimeUnit.SECONDS)
        }
        suspend fun frame(marker: Int) {
            val next = requested.get() + 1
            frames.put(ShortArray(Segmenter.FRAME_SAMPLES) { marker.toShort() })
            eventually { requested.get() >= next }
        }
        suspend fun sentence(marker: Int) {
            repeat(4) { frame(marker) }
            repeat(16) { frame(0) }
        }
    }

    @Test fun firstOpenDuringAudioStartupSendsCaptionAndIgnoresLaterMutedAudio() = runBlocking {
        val source = Source()
        val seen = CompletableDeferred<List<Int>>()
        val calls = AtomicInteger()
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val loopback = InetAddress.getByName("127.0.0.1")
        val socket = DatagramSocket(0, loopback).apply { soTimeout = 1_000 }
        val destination = InetSocketAddress(loopback, socket.localPort)
        lateinit var run: VoiceTranslation
        val delivery = VoiceCaptionDelivery(owner, { generation, text, isLatest ->
            Chatbox.send(destination, text, true, false, {}, { run.sendIfCurrent(generation, isLatest, it) })
        }, {}, { error("Loopback caption failed") })
        run = VoiceTranslation(owner, source, Recognizer { audio ->
            calls.incrementAndGet()
            seen.complete(audio.pcm.map(Short::toInt).distinct())
            TranslationLine("zh", "等一下。")
        }, Translator { _, _ -> "<|im_start|>assistant One moment.<|im_end|>" }, TranslationOptions(),
            onCaption = delivery::offer, onCaptionInvalidated = delivery::invalidate) { error(it) }
        try {
            run.signal(listOf(MicSignal.OPEN), time())
            assertEquals(0, source.opened.get())
            run.start()
            eventually { source.opened.get() == 1 }
            run.signal(listOf(MicSignal.OPEN), time())
            delay(6)
            source.allowOpen.countDown()
            eventually { source.requested.get() > 0 }
            source.sentence(1400)
            assertEquals(listOf(1400, 0), withTimeout(1500) { seen.await() })
            eventually { run.pages.singleOrNull()?.text == "One moment." }
            val packet = DatagramPacket(ByteArray(256), 256)
            withContext(Dispatchers.IO) { socket.receive(packet) }
            assertEquals(listOf("/chatbox/input", ",sTF", "One moment."),
                String(packet.data, 0, packet.length, Charsets.UTF_8).split('\u0000').filter(String::isNotEmpty))
            run.signal(listOf(MicSignal.MUTED), time())
            source.sentence(3200)
            eventually { run.state == MicGate.State.MUTED }
            assertEquals(1, calls.get())
            assertEquals(1, source.opened.get())
            assertEquals(0, source.closed.get())
        } finally { source.allowOpen.countDown(); run.stop(); delivery.stop(); socket.close(); owner.cancel() }
        eventually { source.closed.get() == 1 }
        assertTrue(run.pages.isEmpty())
    }

    @Test fun confirmedMuteFlushesTrailingSpeechAndPublishesOnlyPreMuteAudio() = runBlocking {
        val source = Source()
        val detected = CompletableDeferred<List<Int>>()
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val loopback = InetAddress.getByName("127.0.0.1")
        val socket = DatagramSocket(0, loopback).apply { soTimeout = 1500 }
        lateinit var run: VoiceTranslation
        val delivery = VoiceCaptionDelivery(owner, { generation, text, isLatest ->
            Chatbox.send(InetSocketAddress(loopback, socket.localPort), text, true, false, {},
                { run.sendIfCurrent(generation, isLatest, it) })
        }, {}, { error("Loopback caption failed") })
        run = VoiceTranslation(owner, source, Recognizer { audio ->
            assertEquals(AudioSegment.End.MUTED, audio.reason)
            detected.complete(audio.pcm.map(Short::toInt).distinct())
            TranslationLine("zh", "尾句。")
        }, Translator { _, _ -> "Final words." }, TranslationOptions(), onCaption = delivery::offer,
            onCaptionInvalidated = delivery::invalidate) { error(it) }
        try {
            run.start()
            run.verifiedSignal(listOf(MicSignal.OPEN), time())
            delay(6)
            source.allowOpen.countDown()
            eventually { source.requested.get() > 0 }
            repeat(6) { source.frame(1400) }
            run.verifiedSignal(listOf(MicSignal.MUTED), time())
            source.sentence(3200)
            assertEquals(listOf(1400), withTimeout(1500) { detected.await() })
            val packet = DatagramPacket(ByteArray(256), 256)
            withContext(Dispatchers.IO) { socket.receive(packet) }
            val parts = String(packet.data, 0, packet.length, Charsets.UTF_8).split(0.toChar()).filter(String::isNotEmpty)
            assertEquals(listOf("/chatbox/input", ",sTF", "Final words."), parts)
        } finally { source.allowOpen.countDown(); run.stop(); delivery.stop(); socket.close(); owner.cancel() }
    }

    @Test fun avatarSwitchCancelsUnfinishedRecognitionUntilFreshStatus() = runBlocking {
        val source = Source()
        val first = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val run = VoiceTranslation(owner, source, Recognizer {
            if (calls.incrementAndGet() == 1) {
                first.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            } else TranslationLine("zh", "再试一次。")
        }, Translator { _, _ -> "Try again." }, TranslationOptions()) { error(it) }
        suspend fun speak() {
            run.signal(listOf(MicSignal.OPEN), time())
            delay(6)
            source.frame(3200)
            source.sentence(1300)
        }
        try {
            run.start()
            source.allowOpen.countDown()
            eventually { source.requested.get() > 0 }
            speak()
            withTimeout(1500) { first.await() }
            run.signal(listOf(MicSignal.AVATAR_CHANGED), time())
            withTimeout(1500) { cancelled.await() }
            source.sentence(3200)
            assertTrue(run.pages.isEmpty())
            assertEquals(1, calls.get())
            speak()
            eventually { run.pages.singleOrNull()?.text == "Try again." }
            assertEquals(2, calls.get())
        } finally { source.allowOpen.countDown(); run.stop(); owner.cancel() }
        eventually { source.closed.get() == 1 }
    }

    @Test fun queuedCaptionCannotSendAfterReopenCancelsTail() = runBlocking {
        val source = Source()
        val queued = CompletableDeferred<Long>()
        val resumeSend = CompletableDeferred<Unit>()
        val sendFinished = CompletableDeferred<Boolean>()
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val loopback = InetAddress.getByName("127.0.0.1")
        val socket = DatagramSocket(0, loopback).apply { soTimeout = 100 }
        val destination = InetSocketAddress(loopback, socket.localPort)
        lateinit var run: VoiceTranslation
        val delivery = VoiceCaptionDelivery(owner, { generation, text, isLatest ->
            queued.complete(generation)
            resumeSend.await()
            Chatbox.send(destination, text, true, false, {}, { run.sendIfCurrent(generation, isLatest, it) })
                .also { sendFinished.complete(it) }
        }, { error("Stale caption was sent") }, { error("Loopback caption failed") })
        run = VoiceTranslation(owner, source, Recognizer { TranslationLine("zh", "等一下。") },
            Translator { _, _ -> "One moment." }, TranslationOptions(), onCaption = delivery::offer,
            onCaptionInvalidated = delivery::invalidate) { error(it) }
        try {
            run.start()
            run.signal(listOf(MicSignal.OPEN), time())
            delay(6)
            source.allowOpen.countDown()
            eventually { source.requested.get() > 0 }
            source.sentence(1400)
            val generation = withTimeout(1500) { queued.await() }
            run.signal(listOf(MicSignal.MUTED), time())
            assertTrue(run.sendIfCurrent(generation, { true }) {})
            run.signal(listOf(MicSignal.OPEN), time())
            assertFalse(run.sendIfCurrent(generation, { true }) { error("Reopened stale caption") })
            resumeSend.complete(Unit)
            assertFalse(withTimeout(1500) { sendFinished.await() })
            withContext(Dispatchers.IO) {
                assertThrows(SocketTimeoutException::class.java) { socket.receive(DatagramPacket(ByteArray(256), 256)) }
            }
        } finally { source.allowOpen.countDown(); run.stop(); delivery.stop(); socket.close(); owner.cancel() }
        eventually { source.closed.get() == 1 }
    }

    companion object {
        private fun time() = System.nanoTime() / 1_000_000L
        private suspend fun eventually(predicate: () -> Boolean) = withTimeout(1500) {
            while (!predicate()) delay(1)
        }
    }
}
