package io.pocketfbt.translation

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class VoiceDictationTest {
    private class Source : AudioSource {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        val readStarted = AtomicInteger()
        private val frames = LinkedBlockingQueue<ShortArray>()

        override fun open() { opened.incrementAndGet() }
        override fun close() { closed.incrementAndGet() }
        override fun read(): ShortArray? {
            readStarted.incrementAndGet()
            return frames.poll(2, TimeUnit.SECONDS)
        }

        fun give(marker: Int) = ShortArray(Segmenter.FRAME_SAMPLES) { marker.toShort() }.also(frames::add)

        suspend fun recordTen(marker: Int) {
            repeat(10) { give(marker) }
            waitUntil { readStarted.get() == 11 }
        }
    }

    @Test fun releaseClosesTheMicrophoneBeforeRecognitionAndDropsTheLateFrame() = runBlocking {
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val source = Source()
        val captured = CompletableDeferred<ShortArray>()
        val run = VoiceDictation(source, Recognizer { audio ->
            check(source.closed.get() == 1)
            check(audio.pcm.size == 10 * Segmenter.FRAME_SAMPLES && audio.pcm.all { it == 1200.toShort() })
            captured.complete(audio.pcm)
            TranslationLine("zh", "等一下。")
        })
        try {
            run.start(owner)
            source.recordTen(1200)
            assertEquals(VoiceDictation.Stage.RECORDING, run.stage)
            assertFalse(captured.isCompleted)
            run.finish()
            val late = source.give(2000)
            waitUntil { run.stage == VoiceDictation.Stage.COMPLETE }
            assertTrue(late.all { it == 0.toShort() })
            assertEquals("等一下。", run.original)
            assertEquals(1, source.opened.get())
            assertTrue(withTimeout(1_000) { captured.await() }.all { it == 0.toShort() })
        } finally { run.cancel(); owner.cancel() }
    }

    @Test fun aCancelledOrSilentPressDoesNotTranscribe() = runBlocking {
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val calls = AtomicInteger()
        val recognizer = Recognizer { calls.incrementAndGet(); TranslationLine("zh", "一句话。") }
        try {
            val cancelledAudio = Source()
            val cancelled = VoiceDictation(cancelledAudio, recognizer)
            cancelled.start(owner)
            cancelledAudio.recordTen(1200)
            cancelled.cancel()
            cancelledAudio.give(1200)
            waitUntil { cancelledAudio.closed.get() == 1 }
            val silentAudio = Source()
            val silent = VoiceDictation(silentAudio, recognizer)
            silent.start(owner)
            silentAudio.recordTen(0)
            silent.finish()
            silentAudio.give(0)
            waitUntil { silent.stage == VoiceDictation.Stage.FAILED }
            assertTrue(silent.notice.contains("没有听清"))
            assertEquals(0, calls.get())
        } finally { owner.cancel() }
    }

    @Test fun cancellationDuringInferenceErasesTheClipAndDoesNotPublishAResult() = runBlocking {
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val source = Source()
        val captured = CompletableDeferred<ShortArray>()
        val cancelled = CompletableDeferred<Unit>()
        val run = VoiceDictation(source, Recognizer { audio ->
            captured.complete(audio.pcm)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        })
        try {
            run.start(owner)
            source.recordTen(1200)
            run.finish()
            source.give(2000)
            val clip = withTimeout(1_000) { captured.await() }
            run.cancel()
            withTimeout(1_000) { cancelled.await() }
            waitUntil { clip.all { it == 0.toShort() } }
            assertTrue(run.original.isEmpty())
        } finally { run.cancel(); owner.cancel() }
    }

    @Test fun releasingBeforeTheCaptureLockIsAvailableDoesNotOpenTheMicrophone() = runBlocking {
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val source = Source()
        val run = VoiceDictation(source, Recognizer { error("No audio was captured") })
        try {
            voiceCaptureLock.lock()
            try {
                run.start(owner)
                run.finish()
            } finally { voiceCaptureLock.unlock() }
            waitUntil { run.stage == VoiceDictation.Stage.FAILED }
            assertEquals(0, source.opened.get())
            assertEquals(0, source.closed.get())
            assertTrue(run.notice.contains("时间太短"))
        } finally { run.cancel(); owner.cancel() }
    }

    @Test fun dictationAtTheCapClosesTheMicrophoneButStillAllowsSwipeCancellation() = runBlocking {
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val source = Source()
        val calls = AtomicInteger()
        val run = VoiceDictation(source, Recognizer {
            calls.incrementAndGet()
            TranslationLine("zh", "不应写入。")
        })
        try {
            repeat(VoiceDictation.MAX_SECONDS * 1000 / Segmenter.FRAME_MS) { source.give(1300) }
            run.start(owner)
            waitUntil { run.limitReached }
            assertEquals(1, source.closed.get())
            assertEquals(0, calls.get())
            run.cancel()
            delay(10)
            assertTrue(run.original.isEmpty())
            assertEquals(0, calls.get())
        } finally { run.cancel(); owner.cancel() }
    }

    companion object {
        private suspend fun waitUntil(condition: () -> Boolean) = withTimeout(3_000) {
            while (!condition()) delay(3)
        }
    }
}
