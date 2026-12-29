package io.pocketosc.translation

import io.pocketosc.online.OnlineError
import io.pocketosc.online.OnlineException
import io.pocketosc.online.notice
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

    @Test fun failedExtensionDoesNotReportMicrophoneFailureOrPublishPreview() = runBlocking {
        val source = Source()
        val engine = object : io.pocketosc.extensions.ExtensionRecognizer {
            override suspend fun open(request: io.pocketosc.extensions.RecognitionRequest): Nothing {
                throw java.io.IOException("provider details must not escape")
            }
        }
        val run = VoiceDictation(source, ExtensionRecognizerAdapter(engine))
        try {
            run.start(this)
            source.recordTen(1200)
            run.finish()
            source.give(0)
            waitUntil { !run.busy }
            assertEquals(VoiceDictation.Stage.FAILED, run.stage)
            assertEquals(EXTENSION_FAILED, run.notice)
            assertTrue(run.original.isEmpty() && run.stable.isEmpty())
        } finally { run.cancel(); source.give(0) }
    }

    @Test fun extensionReceivesAudioDuringThePressWithoutMakingPreviewPublic() = runBlocking {
        val source = Source()
        val engine = LiveSpeechFixture()
        val run = VoiceDictation(source, engine.adapter, live = false, online = true)
        try {
            run.start(this)
            source.record(9, 1200)
            assertEquals(0, engine.opens.get())
            source.record(6, 1200, 9)
            waitUntil { run.partial == "临时预览。" && engine.frames.get() == 15 }
            assertTrue(run.isHeld)
            assertEquals("", run.stable)
            assertEquals("", run.original)
            assertEquals(0, engine.finishes.get())
            run.finish()
            source.give(1400)
            waitUntil { run.stage == VoiceDictation.Stage.COMPLETE }
            assertEquals("确认结果。", run.original)
            assertEquals(1, engine.opens.get())
            assertEquals(1, engine.finishes.get())
        } finally { run.cancel(); source.give(0) }
    }

    @Test fun streamingRecognizerPreviewStaysUnstableUntilItsFinalResult() = runBlocking {
        val source = Source()
        val previewed = CompletableDeferred<Unit>()
        val allowFinal = CompletableDeferred<Unit>()
        val recognizer = object : StreamingRecognizer {
            override suspend fun recognize(segment: AudioSegment): TranslationLine = recognize(segment) { }

            override suspend fun recognize(
                segment: AudioSegment,
                onPartial: (TranslationLine) -> Unit,
            ): TranslationLine {
                if (segment.reason == AudioSegment.End.HARD_LIMIT) {
                    onPartial(TranslationLine("zh", "扩展临时预览。"))
                    previewed.complete(Unit)
                    allowFinal.await()
                    return TranslationLine("zh", "扩展确认结果。")
                }
                return TranslationLine("zh", "")
            }
        }
        val run = VoiceDictation(source, recognizer, live = false)
        try {
            run.start(this)
            source.record(150, 1200)
            withTimeout(1_000) { previewed.await() }
            assertEquals("扩展临时预览。", run.partial)
            assertTrue(run.stable.isEmpty())

            allowFinal.complete(Unit)
            waitUntil { run.stable == "扩展确认结果。" }
            run.finish()
            source.give(0)
            waitUntil { run.stage == VoiceDictation.Stage.COMPLETE }
            assertEquals("扩展确认结果。", run.original)
        } finally { run.cancel() }
    }

    @Test fun cloudRecognitionOnlySeesSettledSegmentsEvenWithPreviewEnabled() = runBlocking {
        val source = Source()
        val clips = mutableListOf<AudioSegment>()
        val run = VoiceDictation(source, Recognizer { audio ->
            clips += audio
            TranslationLine("zh", "完整片段。")
        }, online = true)
        try {
            run.start(this)
            source.record(80, 1200)
            assertTrue(clips.isEmpty())
            assertTrue(run.partial.isBlank() && run.stable.isBlank())
            source.record(70, 1200, 80)
            waitUntil { run.stable == "完整片段。" }
            assertEquals(AudioSegment.End.HARD_LIMIT, clips.single().reason)
            run.finish()
            source.give(0)
            waitUntil { run.stage == VoiceDictation.Stage.COMPLETE }
            assertEquals("完整片段。", run.original)
            assertTrue(run.stable.isEmpty())
            assertTrue(clips.single().pcm.all { it.toInt() == 0 })
        } finally { run.cancel() }
    }

    @Test fun aFailedFinalCloudSegmentKeepsTheStableDraftAndDisablesAutomaticPosting() = runBlocking {
        val source = Source()
        val expected = OnlineException(OnlineError.RATE_LIMIT, 429)
        val cues = mutableListOf<VoiceDictation.Cue>()
        val clips = mutableListOf<AudioSegment>()
        val run = VoiceDictation(source, Recognizer { audio ->
            clips += audio
            if (audio.reason == AudioSegment.End.MUTED) throw expected
            TranslationLine("zh", "已听清的一句。")
        }, online = true, feedback = cues::add)
        try {
            run.start(this)
            source.record(50, 1200)
            source.record(16, 0, 50)
            waitUntil { run.stable == "已听清的一句。" }
            source.record(20, 1500, 66)
            run.finish()
            source.give(0)
            waitUntil { !run.busy }
            assertEquals(VoiceDictation.Stage.COMPLETE, run.stage)
            assertEquals("已听清的一句。", run.original)
            assertTrue(run.incomplete)
            assertEquals(expected.notice(), run.interruption)
            assertEquals(expected.notice(), run.notice)
            assertEquals(VoiceDictation.Cue.FAILED, cues.last())
            assertEquals(2, clips.size)
            assertTrue(clips.all { segment -> segment.pcm.all { it.toInt() == 0 } })
        } finally { run.cancel() }
    }

    @Test fun transientFailureDoesNotEndTheHoldOrAutoPostAnIncompleteDraft() = runBlocking {
        val source = Source()
        var requests = 0
        var alerts = 0
        val run = VoiceDictation(source, Recognizer {
            if (++requests <= 3) throw OnlineException(OnlineError.TIMEOUT)
            TranslationLine("zh", "保留这一句。")
        }, online = true, onOnlineError = { alerts++ })
        try {
            run.start(this)
            source.record(30, 1200)
            source.record(16, 0, 30)
            waitUntil { requests == 1 }
            source.record(20, 1600, 46)
            source.record(16, 0, 66)
            withTimeout(3_000L) { while (run.stable.isEmpty()) delay(2) }
            assertTrue(run.isHeld && run.incomplete)
            assertEquals(VoiceDictation.Stage.RECORDING, run.stage)
            run.finish()
            source.give(0)
            waitUntil { !run.busy }
            assertEquals(4, requests)
            assertEquals(1, alerts)
            assertEquals("保留这一句。", run.original)
            assertTrue(run.incomplete && run.interruption.contains("超时"))
        } finally { run.cancel() }
    }

    @Test fun authenticationFailureStopsThePressWithoutRetryOrOfflineFallback() = runBlocking {
        val source = Source()
        val expected = OnlineException(OnlineError.AUTH, 401)
        var calls = 0
        val run = VoiceDictation(source, Recognizer { calls++; throw expected }, online = true)
        try {
            run.start(this)
            source.recordTen(1200)
            run.finish()
            source.give(0)
            waitUntil { !run.busy }
            assertEquals(VoiceDictation.Stage.FAILED, run.stage)
            assertEquals(expected.notice(), run.notice)
            assertTrue(run.original.isBlank() && run.stable.isBlank())
            assertEquals(1, calls)
        } finally { run.cancel() }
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

    @Test fun twentySecondsKeepStreamingAndReleaseOnlyRecognizesTheRemainder() = runBlocking {
        val source = Source()
        val clips = mutableListOf<AudioSegment>()
        val cues = mutableListOf<VoiceDictation.Cue>()
        val run = VoiceDictation(source, Recognizer { audio ->
            check(audio.pcm.size <= 3 * AndroidAudioSource.RATE)
            clips += audio
            TranslationLine("zh", "第${clips.size}段。")
        }, live = false, feedback = cues::add)
        try {
            run.start(this)
            var given = 0
            for (i in 1..7) {
                val n = if (i == 1) 150 else 140
                source.record(n, 1200, given)
                given += n
                waitUntil { run.partial.endsWith("第${i}段。") }
                assertEquals(VoiceDictation.Stage.RECORDING, run.stage)
                assertTrue(run.isHeld && run.original.isEmpty())
                assertEquals(0, source.closed.get())
                assertEquals(if (i == 1) 0 else 200, clips.last().overlapMs)
            }
            source.record(45, 1200, given)
            run.finish()
            source.give(0)
            waitUntil { run.stage == VoiceDictation.Stage.COMPLETE }
            assertEquals((1..8).joinToString("") { "第${it}段。" }, run.original)
            assertEquals(8, clips.size)
            assertEquals(20_700L, clips.last().endMs)
            assertEquals(AudioSegment.End.MUTED, clips.last().reason)
            assertTrue(clips.all { sample -> sample.pcm.all { it.toInt() == 0 } })
            assertEquals(listOf(VoiceDictation.Cue.LISTENING, VoiceDictation.Cue.RELEASED), cues)
            assertEquals(1, source.closed.get())
        } finally { run.cancel() }
    }

    @Test fun longPressKeepsNewestSentencesAndWarnsOnlyOnFirstRollover() = runBlocking {
        val source = Source()
        val cues = mutableListOf<VoiceDictation.Cue>()
        var i = 0
        val run = VoiceDictation(source, Recognizer {
            TranslationLine("zh", "第${++i}句" + "最近".repeat(46) + "。")
        }, live = false, feedback = cues::add)
        try {
            run.start(this)
            repeat(10) { n ->
                val base = n * 66
                source.record(50, 1200, base)
                source.record(16, 0, base + 50)
                waitUntil { run.partial.contains("第${n + 1}句") }
                assertTrue(run.partial.length <= 512)
            }
            assertFalse(run.partial.contains("第1句"))
            assertTrue(run.partial.contains("第10句"))
            assertEquals(1, cues.count { it == VoiceDictation.Cue.WARNING })
            assertTrue(run.notice.contains("最近"))
            run.cancel()
            source.give(0)
            waitUntil { source.closed.get() == 1 }
            assertTrue(run.partial.isEmpty() && run.original.isEmpty())
            assertEquals(VoiceDictation.Cue.CANCELLED, cues.last())
        } finally { run.cancel() }
    }

    @Test fun stalledModelCannotGrowTheQueueOrAutoPostAnIncompleteRecording() = runBlocking {
        val source = Source()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var calls = 0
        val run = VoiceDictation(source, Recognizer { audio ->
            if (++calls == 1) { started.complete(Unit); resume.await() }
            TranslationLine("zh", "片段${audio.endMs}。")
        }, live = false)
        try {
            run.start(this)
            source.record(150, 1200)
            withTimeout(1_000) { started.await() }
            source.record(140 * 9, 1200, 150)
            resume.complete(Unit)
            waitUntil { run.partial.contains("片段28200") }
            assertTrue(run.incomplete)
            assertTrue(run.notice.isNotBlank())
            assertTrue(calls in 2..5)
            assertFalse(run.partial.contains("片段3000"))
            run.finish()
            source.give(0)
            waitUntil { run.stage == VoiceDictation.Stage.COMPLETE }
            assertTrue(run.original.contains("片段28200"))
        } finally { run.cancel() }
    }

    @Test fun actualCaptureFailureIsReportedEvenBeforeTheUserLetsGo() = runBlocking {
        var closed = false
        val source = object : AudioSource {
            override fun read(): ShortArray? = null
            override fun close() { closed = true }
        }
        val cues = mutableListOf<VoiceDictation.Cue>()
        val run = VoiceDictation(source, Recognizer { error("No speech") }, feedback = cues::add)
        run.start(this)
        waitUntil { run.stage == VoiceDictation.Stage.FAILED }
        assertFalse(run.isHeld || run.busy)
        assertTrue(closed)
        assertEquals(listOf(VoiceDictation.Cue.FAILED), cues)
        assertTrue(run.original.isEmpty() && run.partial.isEmpty())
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
            assertTrue("A speculative result cannot enter cloud translation", run.stable.isEmpty())
            assertEquals(VoiceDictation.Stage.RECORDING, run.stage)
            assertTrue(run.original.isEmpty())
            assertTrue(preview.await().all { it == 0.toShort() })
            source.record(20, 1500, alreadyRecorded = 60)
            run.finish()
            assertEquals("正在说。", run.partial)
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
            source.record(60, 1500, alreadyRecorded = 60)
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

    @Test fun anUnrecognizedVoicedSpanCannotBeSkippedInAnAutomaticPost() = runBlocking {
        val source = Source()
        val cues = mutableListOf<VoiceDictation.Cue>()
        val phrases = ArrayDeque(listOf("我今天。", "[noise]", "能来。"))
        val run = VoiceDictation(source, Recognizer {
            TranslationLine("zh", phrases.removeFirst())
        }, live = false, feedback = cues::add)
        try {
            run.start(this)
            repeat(3) { n ->
                source.record(50, 1200, n * 66)
                source.record(16, 0, n * 66 + 50)
                waitUntil { phrases.size == 2 - n }
            }
            assertTrue(run.incomplete)
            run.finish()
            source.give(0)
            waitUntil { run.stage == VoiceDictation.Stage.COMPLETE }
            assertEquals("我今天。能来。", run.original)
            assertEquals(1, cues.count { it == VoiceDictation.Cue.WARNING })
        } finally { run.cancel() }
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
