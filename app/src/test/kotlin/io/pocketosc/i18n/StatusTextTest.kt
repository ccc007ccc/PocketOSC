package io.pocketosc.i18n

import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.ChatText
import io.pocketosc.chat.EDITOR_LIMIT
import io.pocketosc.chat.LINE_LIMIT
import io.pocketosc.chat.editProblem
import io.pocketosc.chat.textProblem
import io.pocketosc.online.OnlineError
import io.pocketosc.online.OnlineException
import io.pocketosc.online.notice
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.description
import io.pocketosc.pose.hardwareNotice
import io.pocketosc.translation.BenchmarkRequest
import io.pocketosc.translation.BenchmarkStep
import org.junit.Assert.*
import org.junit.Test

class StatusTextTest {
    private val languages = listOf("en", "ja", "ko")

    @Test fun theSameSessionCanBeRenderedInDifferentLocales() {
        val message = "正在发送第 3/12 页…"
        assertEquals("Sending page 3/12…", statusText(message, "en-US"))
        assertEquals("3/12 ページを送信中…", statusText(message, "ja_JP"))
        assertEquals("3/12페이지 전송 중…", statusText(message, "KO-kr"))
        for (language in listOf("zh", "zh-Hans", "fr", "")) assertEquals(message, statusText(message, language))
        for (language in languages) {
            for (unknown in listOf("", "OSCQuery", "192.168.2.3:9000", "我的设备 · 3/12", "这是我的消息。 已保留语音草稿。")) {
                assertEquals(unknown, statusText(unknown, language))
            }
        }
    }

    @Test fun editorLimitsComeFromValidationAndDoNotAffectChatContent() {
        val overflow = textProblem("a".repeat(CHAT_LIMIT + 37))
        assertEquals("Over the character limit by 37. Shorten the message.", statusText(overflow, "en"))
        val oversized = editProblem("a".repeat(EDITOR_LIMIT + 1))
        for (language in languages) {
            assertTrue(statusText(oversized, language).contains(EDITOR_LIMIT.toString()))
            assertTrue(statusText(textProblem("a\n".repeat(LINE_LIMIT)), language).contains(LINE_LIMIT.toString()))
            assertNotEquals(textProblem(""), statusText(textProblem(""), language))
        }
        val userText = ChatText(plain = overflow)
        assertEquals(overflow, userText.render(null))
    }

    @Test fun deliveryErrorsKeepTheFailedPageAndDraftOutcome() {
        val error = "第 2/17 页发送失败，已停止，不会自动重发。 已保留语音草稿。"
        for (language in languages) {
            val problem = statusText(error, language)
            assertTrue(problem.contains("2/17"))
            assertTrue(problem.endsWith(statusText(" 已保留语音草稿。", language)))
            assertFalse(problem.contains("失败"))
        }
        assertEquals("Keeping the latest speech as you continue.", statusText("已滚动，仅保留最近的语音文字。", "en"))
        assertEquals("Broadcasting every 15 s · Continues in the background",
            statusText("每 15 秒广播 · 后台继续发送", "en"))
    }

    @Test fun onlineRejectionsKeepTheStageHttpStatusAndDraftNotice() {
        val draft = " 已保留语音草稿。"
        for ((reason, code) in listOf(OnlineError.PARAMETERS to 400, OnlineError.NOT_FOUND to 404)) {
            val failure = OnlineException(reason, code)
            for (language in languages + "zh") {
                val speech = statusText(failure.notice(recognition = true), language)
                val text = statusText(failure.notice(), language)
                assertNotEquals(speech, text)
                assertTrue(speech.contains("HTTP $code") && text.contains("HTTP $code"))
                if (language != "zh") {
                    assertNotEquals(failure.notice(recognition = true), speech)
                    assertNotEquals(failure.notice(), text)
                }
                assertEquals(text + statusText(draft, language), statusText(failure.notice() + draft, language))
            }
        }
    }

    @Test fun componentErrorsPreserveNestedTitlesHostsAndResponseCodes() {
        val prefix = PoseModels.FIT1.label + " · "
        val host = "download-1.example.com"
        val message = prefix + host + " 暂不可用（HTTP 429）。"
        for (language in languages) {
            val detail = statusText(message, language)
            assertTrue(detail.startsWith(prefix + host))
            assertTrue(detail.contains("HTTP 429"))
            assertNotEquals(message, detail)
            assertEquals(prefix + "?", statusText(prefix + "?", language))
        }
        assertEquals("Offline · Retry 2/3", statusText("网络中断 · 重试 2/3", "en"))
    }

    @Test fun cameraAndCaptionMessagesAreLocalized() {
        assertEquals("Previous lens unavailable. Using Rear 0.6× · System zoom",
            statusText("上次镜头不可用，改用后置 0.6× · 系统变焦", "en"))
        val id = "usb_1#2"
        for (language in languages) {
            val camera = statusText("相机错误 -8，改用前置镜头 · $id", language)
            assertTrue(camera.contains("-8"))
            assertTrue(camera.contains(id))
            assertFalse(camera.contains("改用"))
            val skipped = "已跳过积压的语音，继续聆听。"
            assertNotEquals(skipped, statusText(skipped, language))
        }
    }

    @Test fun modelAndSpeechLabelsUseActualCatalogEntries() {
        val labels = PoseModels.values().map { it.description } + PoseModels.FIT1.hardwareNotice +
            BenchmarkRequest.entries.map { it.label } + BenchmarkStep.entries.map { it.label }
        for (source in labels) for (language in languages) {
            val localized = statusText(source, language)
            assertNotEquals(language, source, localized)
            assertTrue(localized.isNotBlank())
        }
    }
}
