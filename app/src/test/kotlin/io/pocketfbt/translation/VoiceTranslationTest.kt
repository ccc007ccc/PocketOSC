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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VoiceTranslationTest {
    private class Source : AudioSource {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        val requested = AtomicInteger()
        private val frames = LinkedBlockingQueue<ShortArray>()
        override fun open() { opened.incrementAndGet() }
        override fun close() { closed.incrementAndGet() }
        override fun read(): ShortArray? {
            requested.incrementAndGet()
            return frames.poll(400, TimeUnit.MILLISECONDS)
        }
        suspend fun frame(marker: Int) {
            val next = requested.get() + 1
            frames.put(ShortArray(Segmenter.FRAME_SAMPLES) { marker.toShort() })
            eventually { requested.get() >= next }
        }
    }

    @Test fun gameMuteDropsNewFramesAndAllowsOnlyTheAdmittedTail() = runBlocking {
        val source = Source()
        val seen = CompletableDeferred<List<Int>>()
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val loopback = InetAddress.getByName("127.0.0.1")
        val socket = DatagramSocket(0, loopback).apply { soTimeout = 1_000 }
        val destination = InetSocketAddress(loopback, socket.localPort)
        lateinit var run: VoiceTranslation
        val delivery = VoiceCaptionDelivery(owner, { generation, text, isLatest ->
            Chatbox.send(destination, text, true, false, {}, { run.sendIfCurrent(generation, isLatest, it) })
        }, {}, { error("Loopback caption failed") })
        run = VoiceTranslation(owner, source, Recognizer { audio ->
            seen.complete(audio.pcm.map(Short::toInt).distinct())
            TranslationLine("zh", "等一下。")
        }, Translator { _, _ -> "<|im_start|>assistant One moment.<|im_end|>" }, TranslationOptions(),
            onCaption = delivery::offer, onCaptionInvalidated = delivery::invalidate) { error(it) }
        try {
            run.signal(listOf(MicSignal.MUTED, MicSignal.OPEN), time())
            assertEquals(0, source.opened.get())
            run.start()
            eventually { source.requested.get() > 0 }
            run.signal(listOf(MicSignal.OPEN), time())
            repeat(3) { source.frame(3200) }
            assertFalse(seen.isCompleted)
            run.signal(listOf(MicSignal.MUTED, MicSignal.OPEN), time())
            // A read was in progress during the transition. Only complete post-open reads count.
            delay(6)
            source.frame(3200)
            repeat(4) { source.frame(1400) }
            run.signal(listOf(MicSignal.MUTED), time())
            repeat(3) { source.frame(3200) }
            assertEquals(listOf(1400), withTimeout(1500) { seen.await() })
            eventually { run.pages.singleOrNull()?.text == "One moment." }
            val packet = DatagramPacket(ByteArray(256), 256)
            withContext(Dispatchers.IO) { socket.receive(packet) }
            assertEquals(listOf("/chatbox/input", ",sTF", "One moment."),
                String(packet.data, 0, packet.length, Charsets.UTF_8).split('\u0000').filter(String::isNotEmpty))
            assertEquals(1, source.opened.get())
            assertEquals(0, source.closed.get())
        } finally { run.stop(); delivery.stop(); socket.close(); owner.cancel() }
        eventually { source.closed.get() == 1 }
        assertTrue(run.pages.isEmpty())
    }

    @Test fun avatarSwitchCancelsAnUnfinishedRecognitionAndRequiresResync() = runBlocking {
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
            run.signal(listOf(MicSignal.MUTED, MicSignal.OPEN), time())
            delay(6)
            source.frame(3200)
            repeat(4) { source.frame(1300) }
            run.signal(listOf(MicSignal.MUTED), time())
        }
        try {
            run.start()
            eventually { source.requested.get() > 0 }
            speak()
            withTimeout(1500) { first.await() }
            run.signal(listOf(MicSignal.AVATAR_CHANGED, MicSignal.OPEN), time())
            withTimeout(1500) { cancelled.await() }
            repeat(4) { source.frame(3200) }
            assertTrue(run.pages.isEmpty())
            assertEquals(1, calls.get())
            speak()
            eventually { run.pages.singleOrNull()?.text == "Try again." }
            assertEquals(2, calls.get())
        } finally { run.stop(); owner.cancel() }
        eventually { source.closed.get() == 1 }
    }

    companion object {
        private fun time() = System.nanoTime() / 1_000_000L
        private suspend fun eventually(predicate: () -> Boolean) = withTimeout(1500) {
            while (!predicate()) delay(1)
        }
    }
}
