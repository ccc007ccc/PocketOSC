package io.pocketfbt.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslationOptionsTest {
    private val shown = TranslationOptions(listOf("en", "ja"))

    @Test fun consecutiveTapsKeepLanguageOrderAndBothFlags() {
        val reordered = shown.copy(targets = listOf("ja", "en"))
        val original = checkNotNull(reordered.applyEdit(shown, shown.copy(showOriginal = true)))
        val labels = original.applyEdit(shown, shown.copy(labels = true))
        assertEquals(reordered.copy(showOriginal = true, labels = true), labels)
    }

    @Test fun reorderedListKeepsNewerFlags() {
        val current = shown.copy(labels = true, showOriginal = true)
        val next = shown.copy(targets = shown.targets.reversed())
        assertEquals(current.copy(targets = next.targets), current.applyEdit(shown, next))
        assertEquals(current, current.applyEdit(shown, current))
    }

    @Test fun staleReorderCannotUndoAnotherClientsSelection() {
        val current = shown.copy(targets = listOf("ko"))
        val next = shown.copy(targets = shown.targets.reversed())
        assertNull(current.applyEdit(shown, next))
        assertNull(current.applyEdit(shown, next.copy(showOriginal = true)))
    }
}
