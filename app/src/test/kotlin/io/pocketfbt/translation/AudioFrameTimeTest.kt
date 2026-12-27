package io.pocketfbt.translation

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
}
