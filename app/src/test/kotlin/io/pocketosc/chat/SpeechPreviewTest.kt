package io.pocketosc.chat

import io.pocketosc.translation.Translator
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpeechPreviewTest {
    private val draft = ManualDraft(12, InetSocketAddress("127.0.0.1", 9000), "你好。", true, false, "en", false)

    @Test fun aCompleteIdenticalTranslationCanBeClaimedOnlyOnceByTheSamePress() = runBlocking {
        var calls = 0
        val preview = SpeechPreview(Translator { _, _ -> calls++; "Hello." })
        preview.render(draft)
        assertEquals("Hello.", preview.take(draft)?.text)
        assertNull(preview.take(draft))
        assertEquals(1, calls)
        for (changed in listOf(draft.copy(text = "别的"), draft.copy(revision = 15), draft.copy(sound = false),
            draft.copy(address = InetSocketAddress("127.0.0.1", 9999)), draft.copy(language = "ja"),
            draft.copy(original = true), draft.copy(split = true))) {
            preview.render(draft)
            assertNull(preview.take(changed))
            assertNull(preview.take(draft))
        }
    }

    @Test fun speechKeepsRollingWithSplitOffWithoutClippingTheConfirmedDraft() = runBlocking {
        val spoken = draft.copy(text = "旧".repeat(150) + "。跟上我！", language = null)
        val preview = SpeechPreview(null)
        assertEquals("跟上我！" to true, preview.render(spoken))
        assertNull(preview.take(spoken))
        assertTrue(runCatching { planManual(spoken, null) }.exceptionOrNull() is ManualProblem)
        val expanded = SpeechPreview(Translator { _, _ -> "translated ".repeat(28) + "now" })
        val (page, rolled) = expanded.render(draft)
        assertTrue(rolled && page.endsWith("now") && page.length <= CHAT_LIMIT)
        assertNull(expanded.take(draft))
    }
}
