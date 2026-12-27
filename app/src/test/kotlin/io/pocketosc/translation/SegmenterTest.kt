package io.pocketosc.translation

import org.junit.Assert.*
import org.junit.Test

class SegmenterTest {
    private class Stream {
        private var time = 0L
        private var voice = Vad.SILENCE
        private val input = ShortArray(320)
        private val segmenter = Segmenter(7, 21) { voice }
        val output = mutableListOf<AudioSegment>()

        fun feed(count: Int, decision: Vad, value: Int = 0) {
            voice = decision
            input.fill(value.toShort()) // deliberately reuse the source buffer
            repeat(count) {
                segmenter.push(input, time)?.let { output.add(it) }
                time += 20
            }
        }

        fun mute() { segmenter.finish()?.let { output.add(it) } }
    }

    @Test fun exactlyOnePcm16FrameIsRequiredBeforeVad() {
        assertEquals(320, Segmenter.FRAME_SAMPLES)
        assertEquals(20, Segmenter.FRAME_MS)
        val segmenter = Segmenter(0, 0) { error("invalid frame reached VAD") }
        assertThrows(IllegalArgumentException::class.java) { segmenter.push(ShortArray(319), 0) }
        assertThrows(IllegalArgumentException::class.java) { segmenter.push(ShortArray(640), 0) }
    }

    @Test fun onsetNeedsThreeVotesWithinFiveAndKeeps200msBeforeFirstVote() = Stream().run {
        feed(14, Vad.SILENCE, 8)
        feed(1, Vad.SPEECH, 1)
        feed(1, Vad.SILENCE)
        feed(1, Vad.SPEECH, 2)
        feed(1, Vad.SILENCE)
        feed(1, Vad.SPEECH, 3)
        feed(27, Vad.SILENCE)
        assertTrue(output.isEmpty()) // 540ms
        feed(1, Vad.SILENCE)
        val result = output.single()
        assertEquals(AudioSegment.End.SILENCE, result.reason)
        assertEquals(7L, result.generation)
        assertEquals(21L, result.turnId)
        assertEquals(80L, result.startMs)
        assertEquals(500L, result.endMs) // last voice + 120ms, not the end of the read
        assertEquals(0, result.overlapMs)
        val expected = List(10) { 8 } + listOf(1, 0, 2, 0, 3) + List(6) { 0 }
        assertArrayEquals(ShortArray(expected.size * 320) { expected[it / 320].toShort() }, result.pcm)
    }

    @Test fun silenceAndScatteredPositivesNeverTrigger() = Stream().run {
        feed(500, Vad.SILENCE)
        repeat(50) { feed(2, Vad.SPEECH); feed(3, Vad.SILENCE) }
        mute()
        assertTrue(output.isEmpty())
    }

    @Test fun preRollAndTailDoNotPromoteWeakNoiseButClearShortRepliesSurviveMute() = Stream().run {
        feed(10, Vad.SILENCE)
        feed(8, Vad.WEAK, 1)
        feed(28, Vad.SILENCE)
        assertTrue(output.isEmpty())
        feed(9, Vad.WEAK, 2)
        feed(28, Vad.SILENCE)
        assertEquals(1, output.size)
        feed(3, Vad.SPEECH, 3)
        mute()
        mute()
        assertEquals(2, output.size)
        assertEquals(AudioSegment.End.MUTED, output.last().reason)
        assertEquals((10 + 3) * 320, output.last().pcm.size)
        assertEquals(0, output.last().overlapMs)
        assertTrue(output.last().startMs >= output.first().endMs)
    }

    @Test fun shortPauseStaysInsideSentenceAndMuteTrimsOnlyTrailingSilence() = Stream().run {
        feed(5, Vad.SPEECH, 1)
        feed(17, Vad.SILENCE)
        feed(3, Vad.SPEECH, 2)
        feed(20, Vad.SILENCE)
        assertTrue(output.isEmpty())
        mute()
        val result = output.single()
        assertEquals(620L, result.endMs)
        assertEquals(31 * 320, result.pcm.size)
        assertEquals(2, result.pcm[22 * 320].toInt())
    }

    @Test fun fourSecondsPreferFirstPauseOfAtLeast250msAndNeverOverlap() = Stream().run {
        feed(200, Vad.SPEECH, 1)
        feed(12, Vad.SILENCE)
        assertTrue(output.isEmpty())
        feed(1, Vad.SILENCE)
        val first = output.single()
        assertEquals(AudioSegment.End.PAUSE, first.reason)
        assertEquals(4_120L, first.endMs)
        feed(3, Vad.SPEECH, 2)
        mute()
        assertEquals(2, output.size)
        val second = output.last()
        assertEquals(first.endMs, second.startMs)
        assertEquals(4_320L, second.endMs)
        assertEquals(0, second.overlapMs)
        assertEquals((7 + 3) * 320, second.pcm.size)
    }

    @Test fun hardCutUsesQuietestOfLast500msAndRetainsAllLookahead() = Stream().run {
        feed(374, Vad.SPEECH, 30_000)
        feed(1, Vad.SPEECH, 0) // quieter but outside the search window
        feed(7, Vad.SPEECH, Short.MIN_VALUE.toInt())
        feed(1, Vad.SPEECH, 1)
        feed(16, Vad.SPEECH, 30_000)
        assertTrue(output.isEmpty())
        feed(1, Vad.SPEECH, 30_000)
        val first = output.single()
        assertEquals(AudioSegment.End.HARD_LIMIT, first.reason)
        assertEquals(7_660L, first.endMs)
        assertEquals(0, first.overlapMs)
        mute()
        assertEquals(2, output.size)
        val second = output.last()
        assertEquals(7_460L, second.startMs)
        assertEquals(8_000L, second.endMs)
        assertEquals(200, second.overlapMs)
        val prefix = 10 * 320
        assertArrayEquals(first.pcm.copyOfRange(first.pcm.size - prefix, first.pcm.size),
            second.pcm.copyOfRange(0, prefix))
        assertEquals((10 + 17) * 320, second.pcm.size)
        assertTrue(second.pcm.drop(prefix).all { it.toInt() == 30_000 })
    }

    @Test fun overlapAloneNeverCreatesAnExtraTail() {
        for (silence in listOf(0, 28)) Stream().run {
            feed(400, Vad.SPEECH, 1)
            feed(silence, Vad.SILENCE)
            mute()
            assertEquals(8_000L, output.single().endMs)
        }
    }

    @Test fun continuousThirtySecondsReconstructExactlyAfterRemovingOnlyKnownOverlap() = Stream().run {
        val frames = 1_500
        repeat(frames) { feed(1, Vad.SPEECH, it + 1) }
        mute()
        // Increasing power selects the oldest candidate on every cut (7.52s per piece).
        assertEquals(5, output.size)
        val reconstructed = ShortArray(frames * 320)
        var written = 0
        for ((i, piece) in output.withIndex()) {
            assertEquals(if (i == 0) 0 else 200, piece.overlapMs)
            assertEquals(if (i == output.lastIndex) AudioSegment.End.MUTED else AudioSegment.End.HARD_LIMIT,
                piece.reason)
            assertTrue(piece.pcm.size <= 8 * 16_000)
            assertEquals(written / 16L, piece.startMs + piece.overlapMs)
            val skip = piece.overlapMs * 16
            piece.pcm.copyInto(reconstructed, written, skip)
            written += piece.pcm.size - skip
            assertEquals(written / 16L, piece.endMs)
        }
        assertEquals(30_000L, output.last().endMs)
        assertArrayEquals(ShortArray(frames * 320) { (it / 320 + 1).toShort() }, reconstructed)
    }
}
