package io.pocketosc.translation

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class SenseVoiceDecoderTest {
    private val tokens = listOf("<unk>", "<s>", "</s>", "<|en|>", "<|NEUTRAL|>", "<|Speech|>", "<|withitn|>",
        "▁blue", "▁port", "al", ".", "<|zh|>", "哈", "<|ja|>", "こ", "<|ko|>", "안", "<|yue|>", "喺",
        "<|nospeech|>", "<|Laughter|>", "<|woitn|>")
    private fun table() = tokens.asSequence().mapIndexed { i, token -> "$token $i" }
    private val decoder = SenseVoiceDecoder(table(), tokens.size)

    private fun logits(vararg ids: Int): FloatBuffer {
        val size = ids.size * tokens.size
        val scores = ByteBuffer.allocateDirect(size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for ((row, id) in ids.withIndex()) scores.put(row * tokens.size + id, 5f)
        return scores
    }

    @Test fun skipsLanguageEmotionAndEventTagsAndRestoresSentencePieceWordBoundaries() {
        val line = decoder.decode(logits(3, 4, 5, 6, 7, 7, 0, 8, 9, 20, 10))
        assertEquals(TranslationLine("en", "blue portal."), line)
    }

    @Test fun ctcBlankSeparatesTwoOccurrencesOfTheSameToken() {
        val line = decoder.decode(logits(11, 4, 5, 21, 12, 12, 0, 12, 0, 2))
        assertEquals(TranslationLine("zh", "哈哈"), line)
    }

    @Test fun handlesFiveLanguageTagsAndIgnoresNonSpeech() {
        assertEquals(TranslationLine("ja", "こ"), decoder.decode(logits(13, 4, 5, 6, 14)))
        assertEquals(TranslationLine("ko", "안"), decoder.decode(logits(15, 4, 5, 6, 16)))
        assertEquals(TranslationLine("yue", "喺"), decoder.decode(logits(17, 4, 5, 6, 18)))
        assertTrue(decoder.decode(logits(19, 4, 20, 6, 7)).text.isEmpty())
        assertTrue(decoder.decode(logits(0, 0, 0)).text.isEmpty())
        assertTrue(decoder.decode(logits(3, 4, 20, 6)).text.isEmpty())
    }

    @Test fun rejectsIncompleteTablesAndMalformedScoresAndPropagatesCancellation() {
        assertThrows(IllegalArgumentException::class.java) { SenseVoiceDecoder(table().drop(1), tokens.size) }
        assertThrows(IllegalArgumentException::class.java) { SenseVoiceDecoder(table(), tokens.size - 1) }
        assertThrows(IllegalArgumentException::class.java) { decoder.decode(FloatBuffer.allocate(1)) }
        assertThrows(IllegalStateException::class.java) { decoder.decode(logits(0).put(0, Float.NaN)) }
        assertThrows(CancellationException::class.java) {
            decoder.decode(logits(11, 4, 5, 6, 12)) { throw CancellationException() }
        }
    }
}
