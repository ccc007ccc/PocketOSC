package io.pocketosc.ui.chat

import org.junit.Assert.*
import org.junit.Test

class DictationDraftTest {
    @Test fun replacesAReversedSelectionWithoutAddingSpacesToChinese() {
        val source = "去蓝色传送门。"
        val write = DictationDraft(4, source, 3, 1).insert(4, source, " 红色 ")!!
        assertEquals("去红色传送门。", write.text)
        assertEquals(3, write.cursor)
    }

    @Test fun latinSpeechJoinsExistingWordsWithSpaces() {
        val source = "helloworld"
        val write = DictationDraft(2, source, 5, 5).insert(2, source, "there")!!
        assertEquals("hello there world", write.text)
        assertEquals(11, write.cursor)
    }

    @Test fun cancellationAndCompetingDraftEditsNeverOverwriteText() {
        val source = "当前草稿"
        val take = DictationDraft(3, source, 0, 0)
        assertNull(take.insert(3, source, " "))
        assertNull(take.insert(4, source, "识别到的内容"))
        assertNull(take.insert(3, "另一份草稿", "识别到的内容"))
    }
}
