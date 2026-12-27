package io.pocketfbt.translation

import org.junit.Assert.*
import org.junit.Test

class VoiceStreamTest {
    @Test fun blocksBoundContinuousSpeechByTimeAndText() {
        val blocks = VoiceBlocks()
        val line = TranslationLine("en", "A sentence.")
        assertEquals(0L, blocks.append(line, 1_000).id)
        assertFalse(blocks.willExceed(line, 11_000))
        assertTrue(blocks.willExceed(line, 11_001))
        assertTrue(blocks.willExceed(line.copy(text = "x".repeat(350)), 1_500))
        assertTrue(blocks.close()!!.closed)
        assertEquals(1L, blocks.append(line, 45_000).id)
        assertEquals("A sentence.", blocks.close()!!.context().text)
        assertNull(blocks.close())
    }

    @Test fun captionReplacesProvisionalRowsAndEvictsWholeOldSentences() {
        val caption = RollingVoiceCaption(TranslationOptions())
        fun sentence(value: String) = TranslatedSentence(TranslationLine("zh", "原文"), listOf(TranslationLine("en", value)))
        caption.update(0, listOf(sentence("First draft."), sentence("Second draft.")))
        caption.update(0, listOf(sentence("Revised.")))
        assertEquals("Revised.", caption.text)
        val old = "a".repeat(68) + "."
        val recent = "b".repeat(84) + "."
        caption.update(1, listOf(sentence(old)))
        caption.update(2, listOf(sentence(recent)))
        assertEquals(recent, caption.text)
    }

    @Test fun overlongSingleLineRetainsWholeGraphemes() {
        val caption = RollingVoiceCaption(TranslationOptions())
        val grapheme = "👩🏽‍🚀"
        caption.update(0, listOf(TranslatedSentence(TranslationLine("zh", "原文"),
            listOf(TranslationLine("en", grapheme.repeat(30))))))
        assertTrue(caption.text.startsWith("…"))
        assertTrue(caption.text.length <= 144)
        assertTrue(caption.text.removePrefix("…").replace(grapheme, "").isEmpty())
    }

    @Test fun silenceFlushesAfterShortChunksWithoutClosingTheGameMic() {
        val events = mutableListOf<String>()
        val segmenter = Segmenter(2, 1, streaming = true,
            onSilence = { events += "paused" }, vad = { if (it[0] == 0.toShort()) Vad.SILENCE else Vad.SPEECH })
        var now = 0L
        fun push(marker: Short) {
            segmenter.push(ShortArray(Segmenter.FRAME_SAMPLES) { marker }, now)?.let { events += it.reason.name }
            now += Segmenter.FRAME_MS
        }
        repeat(30) { push(1000) }
        repeat(25) { push(0) }
        repeat(30) { push(1000) }
        repeat(46) { push(0) }
        repeat(24) { push(1000) }
        repeat(20) { push(0) }
        assertEquals(listOf("SILENCE", "SILENCE", "paused", "SILENCE"), events)
    }
}
