package io.pocketosc.translation

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class MicGateTest {
    private class Frames(private val fallback: AudioFrameClock? = null) : AudioSource {
        override var inputSilenced = false
        var now = 0L
        var stamp: CaptureTime? = null
        lateinit var frame: ShortArray
        val segments = mutableListOf<AudioSegment>()
        val cancelled = mutableListOf<Long>()
        val boundaries = mutableListOf<Long>()
        val gate = MicGate(this, { now }, { if (it[0].toInt() == 0) Vad.SILENCE else Vad.SPEECH },
            segments::add, boundaries::add, cancelled::add)

        override fun read() = frame
        override fun discardBufferedAudio(earliestMs: Long) { fallback?.discardBufferedAudio(earliestMs) }
        override fun captureTime(readStartedMs: Long) = if (fallback == null) stamp
            else fallback.time(stamp, readStartedMs, now + Segmenter.FRAME_MS)

        fun feed(value: Int, count: Int, ageMs: Long = 0, timed: Boolean = true) {
            repeat(count) {
                frame = ShortArray(Segmenter.FRAME_SAMPLES) { value.toShort() }
                stamp = if (timed) CaptureTime(now - ageMs, now - ageMs + Segmenter.FRAME_MS) else null
                assertTrue(gate.read())
                assertTrue(frame.all { it.toInt() == 0 })
                now += Segmenter.FRAME_MS
            }
        }
    }

    @Test fun onlyOptedInCaptureWaitsAndItCannotSwitchToAnotherDevice() {
        for (wait in listOf(false, true)) {
            val state = AndroidInputState(wait)
            assertTrue(state.update(false, 11, false))
            assertEquals(wait, state.update(true, null, false))
            if (!wait) {
                assertFalse(state.update(null, 11, true))
                continue
            }
            assertTrue(state.waiting)
            repeat(20) { assertTrue(state.update(true, null, true)) }
            assertTrue(state.update(null, 11, false))
            assertTrue(state.waiting)
            assertTrue(state.update(false, 11, false))
            assertFalse(state.waiting)
            assertFalse(state.update(true, 12, false))
            state.reset()
            assertTrue(state.update(null, 12, false))
            assertTrue(state.update(false, null, true))
            assertTrue(state.waiting)
            assertTrue(state.update(null, 12, false))
            assertFalse(state.waiting)
            repeat(3) { assertTrue(state.update(false, 12, true)) }
            assertFalse(state.update(false, 12, true))
        }
    }

    @Test fun onlyPicoCanWaitForTheOriginalRouteAfterTheSystemUnmutes() {
        val standard = AndroidInputState(false)
        assertTrue(standard.update(false, 3, false))
        assertFalse(standard.update(false, null, false))
        val pico = AndroidInputState(true)
        assertTrue(pico.update(false, 3, false))
        repeat(15) { assertTrue(pico.update(true, null, false)) }
        repeat(3) {
            assertTrue(pico.update(false, null, false))
            assertTrue(pico.waiting)
        }
        assertTrue(pico.update(false, 3, false))
        assertFalse(pico.waiting)
        assertTrue(pico.update(false, null, false))
        assertFalse(pico.update(false, 4, false))
        pico.reset()
        assertTrue(pico.update(false, 4, false))
        repeat(9) { assertTrue(pico.update(false, null, false)) }
        assertFalse(pico.update(false, null, false))
    }

    @Test fun systemSilenceCancelsTheTailAndDrainsTheBufferOnBothEdges() =
        Frames(AudioFrameClock(4 * Segmenter.FRAME_SAMPLES)).run {
            gate.start()
            feed(1100, 12)
            inputSilenced = true
            feed(1200, 200)
            gate.reset() // Manual priority must not resume a silenced recorder.
            feed(1300, 16)
            assertTrue(gate.inputSilenced)
            assertTrue(segments.isEmpty() && boundaries.isEmpty())
            inputSilenced = false
            feed(1400, 1)
            assertFalse(gate.inputSilenced)
            feed(1500, 5, timed = false)
            feed(1600, 6, timed = false)
            feed(0, 16, timed = false)
            assertEquals(setOf(0, 1600), segments.single().pcm.map(Short::toInt).toSet())
            assertEquals(3, cancelled.size)
            for (id in cancelled) assertFalse(gate.deliver(id) { error("Old caption") })
            inputSilenced = true
            feed(1700, 2)
            gate.stop()
            assertFalse(gate.inputSilenced)
            assertFalse(gate.read())
        }

    @Test fun gameMicMustBeReconfirmedAfterSystemSilence() = Frames().run {
        gate.start(followGameMic = true)
        gate.observe(false, now)
        feed(1100, 12)
        gate.observe(false, now)
        feed(1200, 4)
        inputSilenced = true
        feed(1300, 5)
        val staleOpen = now
        gate.observe(false, now)
        assertEquals(0L, gate.openWindow())
        feed(1400, 4)
        inputSilenced = false
        feed(1500, 3)
        gate.observe(false, staleOpen)
        assertEquals(GameMic.WAITING, gate.gameMic)
        feed(1600, 12)
        gate.observe(false, now)
        feed(1700, 10)
        assertTrue(segments.isEmpty() && boundaries.isEmpty())
        gate.observe(false, now)
        gate.observe(true, now)
        assertEquals(setOf(1700), segments.single().pcm.map(Short::toInt).toSet())
        gate.stop()
    }

    @Test fun gameMicRequiresFreshConfirmationAndFlushesOnlyTheOpenTail() = Frames().run {
        gate.start(followGameMic = true)
        feed(1100, 24)
        gate.observe(true, now)
        feed(1200, 24)
        assertTrue(segments.isEmpty())
        gate.observe(false, now)
        feed(1300, 3, ageMs = 100)
        feed(1400, 8)
        val requested = now
        feed(1500, 3) // captured while the HTTP response is still in flight
        gate.observe(false, requested)
        feed(1600, 4)
        gate.observe(true, now)
        gate.observe(true, now)
        val tail = segments.single()
        assertEquals(AudioSegment.End.MUTED, tail.reason)
        assertEquals(requested, tail.endMs)
        assertEquals(setOf(1400), tail.pcm.map(Short::toInt).toSet())
        assertEquals(listOf(tail.generation), boundaries)
        assertTrue(gate.deliver(tail.generation) { true })
        feed(1700, 10)
        gate.observe(false, now)
        feed(1800, 7)
        feed(0, 16)
        assertEquals(1, segments.size)
        gate.observe(false, now)
        assertEquals(listOf(1800, 0), segments.last().pcm.map(Short::toInt).distinct())
        gate.stop()
    }

    @Test fun lostOrExpiredStatusCannotReplayUnverifiedSpeech() = Frames().run {
        gate.start(followGameMic = true)
        gate.observe(false, now)
        feed(1300, 10)
        gate.observe(false, now)
        feed(1400, 8)
        gate.observe(null, now)
        assertEquals(GameMic.WAITING, gate.gameMic)
        assertFalse(gate.deliver(cancelled.single()) { error("Delivered after loss") })
        feed(1500, 8)
        gate.observe(false, now)
        val delayed = now
        feed(1600, 45)
        gate.observe(false, delayed)
        assertEquals(GameMic.WAITING, gate.gameMic)
        assertTrue(segments.isEmpty() && boundaries.isEmpty())
        gate.observe(false, now)
        feed(1700, 10)
        gate.observe(false, now)
        now += 1_000
        gate.expire()
        assertEquals(GameMic.WAITING, gate.gameMic)
        assertTrue(segments.isEmpty())
        gate.observe(false, now)
        feed(1800, 8)
        gate.observe(false, now)
        gate.observe(true, now)
        assertEquals(setOf(1800), segments.single().pcm.map(Short::toInt).toSet())
        gate.stop()
    }

    @Test fun manualInterruptionAndExplicitStopNeverFlushTheTail() = Frames().run {
        gate.start(followGameMic = true)
        gate.observe(false, now)
        feed(1000, 10)
        gate.observe(false, now)
        feed(1200, 3)
        gate.reset()
        assertEquals(GameMic.WAITING, gate.gameMic)
        gate.observe(false, now - 10)
        assertEquals(GameMic.WAITING, gate.gameMic)
        gate.observe(false, now)
        feed(1400, 5)
        gate.observe(false, now)
        gate.stop()
        gate.observe(true, now)
        assertTrue(segments.isEmpty() && boundaries.isEmpty())
    }

    @Test fun delayedPollCannotSendOrReviveAnExpiredTailBeforeTheWatchdogRuns() = Frames().run {
        gate.start(followGameMic = true)
        gate.observe(false, now)
        feed(1400, 8)
        gate.observe(false, now)
        gate.observe(true, now)
        val tail = segments.single().generation
        assertTrue(gate.deliver(tail) { true })
        now += 801
        assertFalse(gate.deliver(tail) { error("Expired tail sent") })
        gate.observe(false, now)
        assertEquals(GameMic.WAITING, gate.gameMic)
        assertEquals(listOf(tail), cancelled)
        gate.stop()
    }

    @Test fun continuousCaptureHasNoGameOrElapsedTimeDependency() = Frames().run {
        assertFalse(gate.read())
        gate.start()
        feed(1000, 1_500)
        feed(0, 45)
        assertEquals(30_900L, now)
        assertEquals(1, boundaries.size)
        assertEquals(1, segments.map { it.generation }.distinct().size)
        assertTrue(segments.size > 10)
        assertTrue(segments.all { it.pcm.size <= 3 * 16_000 })
        assertEquals(1_500 * Segmenter.FRAME_SAMPLES, segments.sumOf { segment ->
            segment.pcm.drop(segment.overlapMs * 16).count { it.toInt() == 1000 }
        })
        assertEquals(30_120L, segments.last().endMs)
        val generation = segments.last().generation
        assertTrue(gate.deliver(generation) { true })
        feed(2000, 6)
        val size = segments.size
        gate.stop()
        gate.stop()
        assertEquals(size, segments.size)
        assertEquals(listOf(generation), cancelled)
        assertFalse(gate.deliver(generation) { error("Sent after stop") })
        assertFalse(gate.read())
    }

    @Test fun resetClearsPrerollAndSkipsOldHardwareFramesAndUntimedFrames() = Frames().run {
        gate.start()
        feed(1111, 10)
        gate.reset()
        val old = cancelled.single()
        feed(2222, 5, ageMs = 120)
        feed(3333, 4, timed = false)
        feed(4444, 5)
        feed(0, 16)
        val segment = segments.single()
        assertEquals(listOf(4444, 0), segment.pcm.map(Short::toInt).distinct())
        assertTrue(gate.current(segment.generation))
        assertFalse(gate.deliver(old) { error("Replayed stale speech") })
        assertTrue(boundaries.isEmpty())
        feed(0, 29)
        assertEquals(listOf(segment.generation), boundaries)
        gate.stop()
    }

    @Test fun repeatedInterruptionsRestartTheBufferDiscardWithoutLosingNewSpeech() =
        Frames(AudioFrameClock(4 * Segmenter.FRAME_SAMPLES)).run {
            gate.start()
            feed(1111, 10, timed = false)
            gate.reset()
            feed(2222, 4, timed = false)
            gate.reset()
            feed(3333, 5, timed = false)
            feed(4444, 6, timed = false)
            feed(0, 16, timed = false)
            val segment = segments.single()
            assertEquals(2, cancelled.size)
            assertEquals(listOf(4444, 0), segment.pcm.map(Short::toInt).distinct())
            assertEquals(6 * Segmenter.FRAME_SAMPLES, segment.pcm.count { it.toInt() == 4444 })
            assertTrue(gate.current(segment.generation))
            gate.stop()
        }

    @Test fun aMeasuredFreshFrameCanPassImmediatelyButAnOldTimestampCannot() =
        Frames(AudioFrameClock(8 * Segmenter.FRAME_SAMPLES)).run {
            gate.start()
            feed(1111, 6)
            gate.reset()
            feed(2222, 3, ageMs = 100)
            feed(3333, 6)
            feed(0, 16)
            val segment = segments.single()
            assertEquals(6 * Segmenter.FRAME_SAMPLES, segment.pcm.count { it.toInt() == 3333 })
            assertEquals(listOf(3333, 0), segment.pcm.map(Short::toInt).distinct())
            gate.stop()
        }

    @Test fun blockedReadCannotHoldUpStopOrDeliverAcrossReset() {
        for (stop in listOf(true, false)) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val frame = ShortArray(Segmenter.FRAME_SAMPLES) { 1800 }
            val gate = MicGate(AudioSource {
                entered.countDown()
                check(release.await(2, TimeUnit.SECONDS))
                frame
            }, { 0L }, { error("Stale frame reached VAD") }, { error("Unexpected segment") }, {}, {})
            gate.start()
            val result = FutureTask<Boolean> { gate.read() }
            val read = thread { result.run() }
            try {
                assertTrue(entered.await(1, TimeUnit.SECONDS))
                if (stop) gate.stop() else gate.reset()
                assertTrue(read.isAlive)
            } finally {
                release.countDown()
                read.join(1_000)
                gate.stop()
            }
            assertFalse(read.isAlive)
            assertEquals(!stop, result.get())
            assertTrue(frame.all { it.toInt() == 0 })
        }
    }

    @Test fun invalidFramesEndCaptureWithoutSendingATail() {
        for (frame in listOf(null, ShortArray(100) { 500 })) {
            val gate = MicGate(AudioSource { frame }, { 0L }, { error("Bad frame reached VAD") },
                { error("Unexpected segment") }, {}, {})
            gate.start()
            assertFalse(gate.read())
            gate.stop()
            if (frame != null) assertTrue(frame.all { it.toInt() == 0 })
        }
    }
}
