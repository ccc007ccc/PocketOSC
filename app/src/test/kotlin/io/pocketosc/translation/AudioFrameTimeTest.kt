package io.pocketosc.translation

import org.junit.Assert.*
import org.junit.Test

class AudioFrameTimeTest {
    @Test fun matchesCapturePositionAndBoundsBothEdges() {
        val anchor = 1_000_800_000L
        assertEquals(CaptureTime(960, 981), audioFrameTime(960, 1600, anchor, 1_010_000_000))
        assertEquals(CaptureTime(1000, 1021), audioFrameTime(1600, 1600, anchor, 1_020_000_000))
    }

    @Test fun unusableTimestampDoesNotTurnIntoAReadTimeGuess() {
        assertNull(audioFrameTime(0, 0, 0, 1_000_000_000))
        assertNull(audioFrameTime(0, 0, 1_100_000_000, 1_000_000_000))
        assertNull(audioFrameTime(0, 0, 1_000_000_000, 1_700_000_000))
        assertNull(audioFrameTime(16000, 1600, 1_000_000_000, 1_020_000_000))
        assertNull(audioFrameTime(0, 100000, 1_000_000_000, 1_020_000_000))
    }

    @Test fun continuousUntimedReadsKeepTheirPcmCadenceAndRecoverAfterStalls() {
        val clock = AudioFrameClock(4 * Segmenter.FRAME_SAMPLES)
        repeat(1_500) { frame ->
            val start = 1_000L + frame * 20
            val jitter = (frame % 4).toLong()
            assertEquals(CaptureTime(start, start + 20), clock.time(null, start + jitter, start + 20 + jitter))
        }
        val delayed = checkNotNull(clock.time(null, 31_000, 32_000))
        assertTrue(delayed.startMs in 31_900L..31_980L)
        val hardware = CaptureTime(31_963, 31_984)
        assertSame(hardware, clock.time(hardware, 32_000, 32_004))
        assertEquals(CaptureTime(31_983, 32_003), clock.time(null, 32_004, 32_020))
    }

    @Test fun unverifiedReadsMustDrainEvenANonIntegralBufferAndACrossingFrame() {
        val clock = AudioFrameClock(4 * Segmenter.FRAME_SAMPLES + 1)
        clock.discardBufferedAudio(1_000)
        repeat(6) { assertNull(clock.time(null, 1_000, 1_001)) }
        assertEquals(CaptureTime(1_000, 1_020), clock.time(null, 1_000, 1_020))
        clock.discardBufferedAudio(1_020)
        assertEquals(CaptureTime(1_000, 1_020), clock.time(CaptureTime(1_000, 1_020), 1_020, 1_021))
        assertNull(clock.time(null, 1_021, 1_022))
        val hardware = CaptureTime(1_020, 1_040)
        assertSame(hardware, clock.time(hardware, 1_020, 1_040))
        assertEquals(CaptureTime(1_040, 1_060), clock.time(null, 1_040, 1_060))
    }
}
