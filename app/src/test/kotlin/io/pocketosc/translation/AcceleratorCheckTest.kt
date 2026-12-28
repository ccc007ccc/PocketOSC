package io.pocketosc.translation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcceleratorCheckTest {
    @Test fun englishAcceptsPunctuationButRejectsCorruptOutput() {
        assertTrue(AcceleratorCheck.transcriptSupported(OFFLINE_BENCHMARK_REFERENCE))
        assertTrue(AcceleratorCheck.transcriptSupported("Please WAIT for me, by the blue portal!"))
        for (bad in listOf("", "Please wait for me next to the river.",
            "Blue portal wait wait wait wait", "wait for blue portal portal portal portal portal",
            OFFLINE_BENCHMARK_REFERENCE.repeat(3))) {
            assertFalse(bad, AcceleratorCheck.transcriptSupported(bad))
        }
    }

    @Test fun translationAcceptsWordingVariationsButRejectsStallsAndEchoes() {
        assertTrue(AcceleratorCheck.translationSupported("请在蓝色传送门旁等我。"))
        assertTrue(AcceleratorCheck.translationSupported("请在蓝色入口旁等待。"))
        for (bad in listOf("", OFFLINE_BENCHMARK_REFERENCE, "请在旁边等我。", "请在蓝色传送门旁等我。".repeat(2))) {
            assertFalse(bad, AcceleratorCheck.translationSupported(bad))
        }
    }
}
