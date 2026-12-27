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
            record(10, marker)
        }

        suspend fun record(count: Int, marker: Int, alreadyRecorded: Int = 0) {
            repeat(count) { give(marker) }
            waitUntil { readStarted.get() >= alreadyRecorded + count + 1 }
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
            assertTrue(run.level in 0.1f..1f)
            assertFalse(captured.isCompleted)
            run.finish()
            assertEquals(0f, run.level)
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

    @Test fun livePressPublishesPartialBeforeReleaseAndFinalPassIncludesNewFrames() = runBlocking {
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val source = Source()
        val preview = CompletableDeferred<ShortArray>()
        val final = CompletableDeferred<ShortArray>()
        val run = VoiceDictation(source, Recognizer { audio ->
            when (audio.reason) {
                AudioSegment.End.PAUSE -> {
                    check(source.closed.get() == 0)
                    check(audio.pcm.size == 60 * Segmenter.FRAME_SAMPLES && audio.pcm.all { it == 1200.toShort() })
                    preview.complete(audio.pcm)
                    TranslationLine("zh", "正在说。")
                }
                AudioSegment.End.MUTED -> {
                    check(source.closed.get() == 1)
                    val prefix = 60 * Segmenter.FRAME_SAMPLES
                    check(audio.pcm.size == 80 * Segmenter.FRAME_SAMPLES)
                    check(audio.pcm.indices.all { audio.pcm[it] == if (it < prefix) 1200.toShort() else 1500.toShort() })
                    final.complete(audio.pcm)
                    TranslationLine("zh", "我说完了。")
                }
                else -> error("Unexpected ASR request")
            }
        }, live = true)
        try {
            run.start(owner)
            source.record(60, 1200)
            waitUntil { run.partial == "正在说。" }
            assertEquals(VoiceDictation.Stage.RECORDING, run.stage)
            assertTrue(run.original.isEmpty())
            assertTrue(preview.await().all { it == 0.toShort() })
            source.record(20, 1500, alreadyRecorded = 60)
            run.finish()
            assertTrue(run.partial.isEmpty())
            source.give(2000)
            waitUntil { run.stage == VoiceDictation.Stage.COMPLETE }
            assertEquals("我说完了。", run.original)
            assertTrue(final.await().all { it == 0.toShort() })
        } finally { run.cancel(); owner.cancel() }
    }

    @Test fun cancellingLivePressStopsInferenceAndDiscardsPendingSnapshots() = runBlocking {
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val source = Source()
        val captured = CompletableDeferred<ShortArray>()
        val cancelled = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val run = VoiceDictation(source, Recognizer { audio ->
            check(audio.reason == AudioSegment.End.PAUSE)
            calls.incrementAndGet()
            captured.complete(audio.pcm)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }, live = true)
        try {
            run.start(owner)
            source.record(60, 1200)
            val clip = withTimeout(1_000) { captured.await() }
            source.record(120, 1500, alreadyRecorded = 60)
            run.cancel()
            source.give(2000)
            withTimeout(1_000) { cancelled.await() }
            waitUntil { source.closed.get() == 1 && clip.all { it == 0.toShort() } }
            assertEquals(1, calls.get())
            assertTrue(run.partial.isEmpty())
            assertTrue(run.original.isEmpty())
        } finally { run.cancel(); owner.cancel() }
    }

    @Test fun releaseCancelsSlowPartialBeforeRecognizingTheWholeClip() = runBlocking {
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val source = Source()
        val started = CompletableDeferred<ShortArray>()
        val run = VoiceDictation(source, Recognizer { audio ->
            if (audio.reason == AudioSegment.End.PAUSE) {
                started.complete(audio.pcm)
                // Deliberately return late to exercise final capture's cancellation guard.
                try { awaitCancellation() } catch (_: kotlinx.coroutines.CancellationException) {
                    TranslationLine("zh", "过时结果。")
                }
            } else {
                check(audio.pcm.size == 70 * Segmenter.FRAME_SAMPLES)
                check(started.await().all { it == 0.toShort() })
                TranslationLine("zh", "完整结果。")
            }
        }, live = true)
        try {
            run.start(owner)
            source.record(60, 1200)
            withTimeout(1_000) { started.await() }
            source.record(10, 1500, alreadyRecorded = 60)
            run.finish()
            source.give(2000)
            waitUntil { run.stage == VoiceDictation.Stage.COMPLETE }
            assertEquals("完整结果。", run.original)
            assertTrue(run.partial.isEmpty())
        } finally { run.cancel(); owner.cancel() }
    }

    @Test fun isolatedTapCannotBecomeAnAutomaticMessage() = runBlocking {
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val source = Source()
        val run = VoiceDictation(source, Recognizer { error("A tap should not go to ASR") }, live = true)
        try {
            run.start(owner)
            source.record(1, Short.MAX_VALUE.toInt())
            source.record(65, 0, alreadyRecorded = 1)
            run.finish()
            source.give(0)
            waitUntil { run.stage == VoiceDictation.Stage.FAILED }
            assertTrue(run.notice.contains("没有听清"))
            assertTrue(run.partial.isEmpty() && run.original.isEmpty())
        } finally { run.cancel(); owner.cancel() }
    }

    @Test fun noiseLabelsAreNotTranscribedIntoAnEditableOrPublishedMessage() = runBlocking {
        for (text in listOf("[noise]", "【笑声】。", "<|im_start|>assistant …<|im_end|>")) {
            val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
            val source = Source()
            val run = VoiceDictation(source, Recognizer { TranslationLine("en", text) })
            try {
                run.start(owner)
                source.recordTen(1200)
                run.finish()
                source.give(0)
                waitUntil { run.stage == VoiceDictation.Stage.FAILED }
                assertTrue(run.original.isEmpty())
            } finally { run.cancel(); owner.cancel() }
        }
    }

    @Test fun aCancelledModelRequestDoesNotLeaveDictationProcessingForever() = runBlocking {
        val owner = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val source = Source()
        val run = VoiceDictation(source, Recognizer { throw kotlinx.coroutines.CancellationException("Model reset") })
        try {
            run.start(owner)
            source.recordTen(1200)
            run.finish()
            source.give(0)
            waitUntil { run.stage == VoiceDictation.Stage.FAILED }
            assertFalse(run.busy)
            assertTrue(run.notice.isNotBlank())
            assertTrue(run.original.isEmpty())
        } finally { run.cancel(); owner.cancel() }
    }

    companion object {
        private suspend fun waitUntil(condition: () -> Boolean) = withTimeout(3_000) {
            while (!condition()) delay(3)
        }
    }
}
