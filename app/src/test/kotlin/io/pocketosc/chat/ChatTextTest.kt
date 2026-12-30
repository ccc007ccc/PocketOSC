package io.pocketosc.chat

import io.pocketosc.quest.Hardware
import io.pocketosc.quest.Reading
import java.nio.charset.StandardCharsets
import org.junit.Assert.*
import org.junit.Test

class ChatTextTest {
    private val quest = Reading(Hardware("Quest 3", "SXR2230P", "Adreno", "14", 6),
        0, 81, 8L * 1048576, 6L * 1048576)

    @Test fun plainTextNeverExpandsOrNeedsAReading() {
        val text = "你好 🌍\n{cpu} {{model}}"
        val manual = ChatText().edit(text)
        assertFalse(manual.telemetry)
        assertEquals(text, manual.render(null))
        assertEquals(text, manual.render(quest))
        val template = manual.copy(telemetry = true).edit("{model} {unknown}")
        assertEquals("Quest 3 {unknown}", template.render(quest))
        assertEquals(text, template.copy(telemetry = false).editor)
        assertEquals("{model} {unknown}", template.editor)
    }

    @Test fun everyTokenUsesTheBrowserDisplayValue() {
        val template = fields.keys.joinToString("|") { "{$it}" }
        val all = ChatText(telemetry = true, template = template)
        assertEquals("Quest 3|SXR2230P|Adreno|6|Android 14|0%|81%|75%|6.0 / 8.0 GiB|—", all.render(quest))
        assertEquals(fields.keys.joinToString("|") { fieldValue(it, quest) }, all.render(quest))
        assertEquals(fields.keys.joinToString("|") { "—" }, all.render(null))
        assertEquals("CPU 0% · GPU 81% · RAM 75%", all.edit(SHORT_TEMPLATE).render(quest))
    }

    @Test fun templateNeedsExactlyItsOwnSources() {
        val pulse = ChatText(telemetry = true, template = HEART_TEMPLATE)
        assertTrue(pulse.needsHeart)
        assertFalse(pulse.needsDevice)
        assertEquals("♥ 74 bpm", pulse.render(null, 74))
        assertFalse(pulse.copy(telemetry = false).needsHeart)
        assertFalse(pulse.edit("{unknown}").needsDevice)
        assertFalse(pulse.edit(DEFAULT_TEMPLATE).needsHeart)
        assertTrue(pulse.edit(SHORT_TEMPLATE).needsDevice)
        val all = pulse.edit(FULL_TEMPLATE)
        assertTrue(all.needsDevice && all.needsHeart)
        fields.keys.forEach { assertTrue("Missing $it", "{$it}" in FULL_TEMPLATE) }
        broadcastPresets.forEach {
            val display = pulse.edit(it.template).render(quest, 104)
            assertEquals("", textProblem(display))
            assertFalse(display.contains("{"))
        }
    }

    @Test fun linesAndLengthAreCheckedAfterRendering() {
        assertEquals("", textProblem("行\n".repeat(8) + "末行"))
        for (breakText in listOf("\n", "\r", "\r\n")) {
            assertTrue(textProblem("行$breakText".repeat(9)).isNotEmpty())
        }
        assertTrue(textProblem(" ").isNotEmpty())
        assertTrue(textProblem("💚".repeat(72)).isEmpty())
        assertTrue(textProblem("💚".repeat(73)).isNotEmpty())
        val template = ChatText(telemetry = true)
        assertTrue(textProblem(template.edit("{model}".repeat(22)).render(quest)).isNotEmpty())
        assertTrue(textProblem(template.edit("{cpu}".repeat(30)).render(quest)).isEmpty())
    }

    @Test fun invalidEditorSettingsNeverReachTheSender() {
        intervals.forEach { assertEquals(it, ChatText(seconds = it).seconds) }
        for (bad in listOf(0, -1, 1, 2, 4, 600)) {
            assertThrows(IllegalArgumentException::class.java) { ChatText(seconds = bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { ChatText(template = "t".repeat(EDITOR_LIMIT+1)) }
        assertThrows(IllegalArgumentException::class.java) { ChatText(plain = "t".repeat(EDITOR_LIMIT+1)) }
        assertThrows(IllegalArgumentException::class.java) { ChatText(template = "a\u0000b") }
        assertThrows(IllegalArgumentException::class.java) { ChatText(plain = "a\u0000b") }
    }

    @Test fun longPasteStaysEditableButCannotBecomeAnOscPacket() {
        for (n in listOf(CHAT_LIMIT + 1, EDITOR_LIMIT)) {
            val message = "发".repeat(n)
            val draft = ChatText(telemetry = false).edit(message)
            assertEquals(message, draft.editor)
            assertTrue(textProblem(draft.render(null)).isNotEmpty())
            assertThrows(IllegalArgumentException::class.java) { Chatbox.packet(draft.editor, true) }
            assertEquals("", textProblem(draft.edit(message.take(CHAT_LIMIT)).editor))
        }
    }

    @Test fun manualLineCountIncludesEmptyLinesAndTreatsCrLfAsOneBreak() {
        assertEquals(1, chatLines(""))
        assertEquals(5, chatLines("\r\n\n今\r天\n"))
        val message = "你好\r\n".repeat(8)
        assertEquals(9, chatLines(message))
        assertTrue(textProblem(message).isEmpty())
        assertTrue(textProblem(message + "\r").isNotEmpty())
    }

    @Test fun incompleteEmojiCannotTurnIntoQuestionMarksOnTheWire() {
        for (bad in listOf("\ud83d", "a\ud83c ", "\udf0d!", "🌍\udf0d")) {
            assertThrows(IllegalArgumentException::class.java) { Chatbox.packet(bad, false) }
        }
        val text = "  你好\n🌍 {cpu}  "
        val parts = String(Chatbox.packet(text, true), Charsets.UTF_8).split('\u0000').filter(String::isNotEmpty)
        assertEquals(listOf("/chatbox/input", ",sTF", text), parts)
    }

    @Test fun publishAndSoundAreIndependentBooleans() {
        for (publish in listOf(true,false)) for (sound in listOf(true,false)) {
            val expected = ",s" + (if (publish) "T" else "F") + (if (sound) "T" else "F")
            val packet = Chatbox.packet("晚安", publish, sound)
            assertEquals(0, packet.size % 4)
            val values = String(packet, StandardCharsets.UTF_8).split('\u0000').filter(String::isNotEmpty)
            assertEquals(listOf("/chatbox/input", expected, "晚安"), values)
        }
    }
}
