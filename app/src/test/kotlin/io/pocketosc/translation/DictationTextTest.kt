package io.pocketosc.translation

import org.junit.Assert.*
import org.junit.Test

class DictationTextTest {
    @Test fun provisionalReadingsDoNotBecomePrefixesOfFinalText() {
        val capture = DictationText()
        capture.append("跟我走到蓝色传送门", false, false)
        assertEquals("跟我走到蓝色传送门旁边", capture.append("蓝色传送门旁边", true, true))
        assertEquals("跟我走到蓝色传送门附近。", capture.append("蓝色传送门附近。", true, false))
        capture.gap()
        capture.append("好", false, false)
        assertTrue(capture.append("好", false, false).endsWith("好好"))
    }

    @Test fun preferSentencesAndKeepEmojiAndCombiningSequencesTogether() {
        assertEquals("最新一句。", recentSpeech("很久以前的一句话。最新一句。", 7))
        assertEquals("next", recentSpeech("go👩‍👩‍👧‍👧next", 10))
        assertEquals("ok", recentSpeech("xxe\u0301ok", 3))
        assertEquals("", recentSpeech("xyz", 0))
        assertEquals("👩‍👩‍👧‍👧next", recentSpeech("go👩‍👩‍👧‍👧next", 15))
    }
}
