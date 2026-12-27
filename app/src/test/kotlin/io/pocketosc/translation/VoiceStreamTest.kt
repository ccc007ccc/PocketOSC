package io.pocketosc.translation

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

    @Test fun revisionAndClosureRetainTheActualCaptureEndTime() {
        val blocks = VoiceBlocks()
        val line = TranslationLine("zh", "出发。")
        val first = blocks.appendAll(line, 0, 800).single()
        val revision = blocks.appendAll(line, 1_000, 1_500).single()
        val updates = blocks.appendAll(line, 11_000, 12_000)
        assertEquals(800L, first.endMs)
        assertEquals(1_500L, revision.endMs)
        assertEquals(listOf(800L, 1_500L), revision.captureEnds)
        assertEquals("出发。", revision.context(skip = 1).text)
        assertEquals(1_500L, updates.first().endMs)
        assertTrue(updates.first().closed)
        assertEquals(12_000L, updates.last().endMs)
        assertEquals(12_000L, blocks.close()!!.endMs)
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

    @Test fun silenceFlushesAfterShortChunksWithoutStoppingCapture() {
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

    @Test fun oversizedRecognitionIsSplitAtGraphemesWithoutLosingItsSuffix() {
        val source = "a".repeat(358) + "👩🏽‍🚀" + "分段文字".repeat(125) + "保留结尾"
        val blocks = VoiceBlocks()
        val updates = blocks.appendAll(TranslationLine("zh", source), 10, 2_920)
        val closed = updates.filter { it.closed } + checkNotNull(blocks.close())
        assertEquals(3, closed.size)
        assertEquals(source, closed.joinToString("") { it.context().text })
        assertTrue(closed[1].context().text.startsWith("👩🏽‍🚀"))
        assertTrue(closed.all { it.context().text.length <= VoiceBlocks.MAX_TEXT })
    }

    @Test fun missingTranslationDoesNotFallBackToPublicOriginal() {
        val line = TranslatedSentence(TranslationLine("zh", "不要原样发出。"), emptyList())
        fun format(vararg targets: String): FormattedVoice {
            val options = TranslationOptions(targets.toList(), showOriginal = true)
            return formatVoice(listOf(line), options, RollingVoiceCaption(options))
        }
        assertTrue(format("en").pages.isEmpty())
        assertTrue(format("en", "zh").rows.isEmpty())
        assertEquals(line.source.text, format("zh").pages.single().text)
        assertEquals("", format("ZH").notice)
    }

    @Test fun aPartialTranslationIsNeverPassedOffAsAFullRefinement() {
        val targets = listOf("en", "ja")
        val source = listOf(TranslationLine("zh", "等等。"), TranslationLine("zh", "别走。"))
        val refined = TranslatedSentence(TranslationLine("zh", "等等。别走。"), listOf(TranslationLine("ja", "待って。行かないで。")))
        val first = TranslatedSentence(source.first(), listOf(TranslationLine("en", "Wait.")))
        val second = TranslatedSentence(source.last(), listOf(TranslationLine("en", "Stay.")))
        assertEquals(refined, completeRefinement(targets, source, refined, listOf(first)))
        assertEquals(refined, completeRefinement(targets, source, refined, listOf(first, second.copy(translations = emptyList()))))
        val complete = completeRefinement(targets, source, refined, listOf(first, second))
        assertEquals(listOf("Wait. Stay.", "待って。行かないで。"), complete.translations.map { it.text })
    }

    @Test fun meterBoundsPcmExtremesAndCanForgetSpeechImmediately() {
        val meter = SpeechMeter()
        fun frame(value: Short) = meter.accept(ShortArray(Segmenter.FRAME_SAMPLES) { value })
        assertEquals(Vad.SILENCE, frame(0))
        assertEquals(0f, meter.level)
        assertEquals(Vad.WEAK, frame(340))
        assertTrue(meter.level in 0.1f..0.5f)
        assertEquals(Vad.SPEECH, frame(Short.MIN_VALUE))
        assertEquals(1f, meter.level)
        meter.reset()
        assertEquals(0f, meter.level)
    }
}
