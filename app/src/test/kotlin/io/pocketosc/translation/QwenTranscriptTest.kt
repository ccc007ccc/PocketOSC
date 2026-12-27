package io.pocketosc.translation

import org.junit.Assert.*
import org.junit.Test

class QwenTranscriptTest {
    @Test fun parseAutoDetectedModelLanguageBeforeTheDelimiter() {
        assertEquals(TranslationLine("zh", "你好。"), parseQwenTranscript(" language Chinese<asr_text>你好。 "))
        assertEquals(TranslationLine("en", "Language matters."), parseQwenTranscript("language English<asr_text>Language matters."))
        assertEquals(TranslationLine("ja", "青い空"), parseQwenTranscript("language Japanese<asr_text>青い空"))
        assertEquals(TranslationLine("ko", "안녕하세요"), parseQwenTranscript("language Korean<asr_text>안녕하세요"))
        assertEquals(TranslationLine("und", "Hello"), parseQwenTranscript("Hello"))
    }

    @Test fun rejectSilenceProtocolTokensAndMalformedFrames() {
        for (bad in listOf("", "language English", "language None<asr_text>", "<asr_text>\u0000",
            "language Chinese<asr_text>你好<|im_end|>", "<asr_text>Hello<asr_text>Bye")) {
            assertThrows(IllegalStateException::class.java) { parseQwenTranscript(bad) }
        }
    }
}
