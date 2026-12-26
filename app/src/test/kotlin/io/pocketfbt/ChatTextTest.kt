package io.pocketfbt

import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.StandardCharsets

class ChatTextTest {
    private val quest = Reading(Hardware("Quest 3", "SXR2230P", "Adreno", "14", 6),
        0, 81, 8L * 1048576, 6L * 1048576)

    @Test fun plainTextNeverExpandsOrNeedsAReading() {
        val text = "你好 🌍\n{cpu} {{model}}"
        val manual = ChatText(telemetry = false).edit(text)
        assertEquals(text, manual.render(null))
        assertEquals(text, manual.render(quest))
        val template = manual.copy(telemetry = true).edit("{model} {unknown}")
        assertEquals("Quest 3 {unknown}", template.render(quest))
        assertEquals(text, template.copy(telemetry = false).editor)
        assertEquals("{model} {unknown}", template.editor)
    }

    @Test fun everyTokenUsesTheBrowserDisplayValue() {
        val template = fields.keys.joinToString("|") { "{$it}" }
        val all = ChatText(template = template)
        assertEquals("Quest 3|SXR2230P|Adreno|6|Android 14|0%|81%|75%|6.0 / 8.0 GiB", all.render(quest))
        assertEquals(fields.keys.joinToString("|") { fieldValue(it, quest) }, all.render(quest))
        assertEquals(fields.keys.joinToString("|") { "—" }, all.render(null))
        assertEquals("CPU 0% · GPU 81% · RAM 75%", all.edit(SHORT_TEMPLATE).render(quest))
    }

    @Test fun linesAndLengthAreCheckedAfterRendering() {
        assertEquals("", textProblem("行\n".repeat(8) + "末行"))
        for (breakText in listOf("\n", "\r", "\r\n")) {
            assertTrue(textProblem("行$breakText".repeat(9)).isNotEmpty())
        }
        assertTrue(textProblem(" ").isNotEmpty())
        assertTrue(textProblem("💚".repeat(72)).isEmpty())
        assertTrue(textProblem("💚".repeat(73)).isNotEmpty())
        assertTrue(textProblem(ChatText(template = "{model}".repeat(22)).render(quest)).isNotEmpty())
        assertTrue(textProblem(ChatText(template = "{cpu}".repeat(30)).render(quest)).isEmpty())
    }

    @Test fun invalidEditorSettingsNeverReachTheSender() {
        intervals.forEach { assertEquals(it, ChatText(seconds = it).seconds) }
        for (bad in listOf(0, -1, 1, 2, 4, 600)) {
            assertThrows(IllegalArgumentException::class.java) { ChatText(seconds = bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { ChatText(template = "t".repeat(TEMPLATE_LIMIT+1)) }
        assertThrows(IllegalArgumentException::class.java) { ChatText(plain = "t".repeat(CHAT_LIMIT+1)) }
        assertThrows(IllegalArgumentException::class.java) { ChatText(template = "a\u0000b") }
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
