package io.pocketfbt

import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.core.content.edit
import kotlinx.coroutines.*

internal enum class Delivery { DRAFT, POST, REPEAT }
internal data class SentMessage(val id: Long, val text: String)

/** Captures a destination and an input snapshot for the entire send. Drafts and history stay in memory. */
internal class ChatSession(
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val monitor: QuestMonitor,
    private val osc: OscSettings,
    private val processor: TextProcessor = TextProcessor { it },
    private val changed: () -> Unit
) {
    var input by mutableStateOf(ChatText(
        telemetry = prefs.getBoolean("useTelemetry", false),
        template = prefs.getString("template", DEFAULT_TEMPLATE) ?: DEFAULT_TEMPLATE,
        seconds = prefs.getInt("interval", 5).takeIf { it in intervals } ?: 5,
        sound = prefs.getBoolean("sound", false)
    ))
        private set
    var revision by mutableLongStateOf(0L)
        private set
    var publishing by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var output by mutableStateOf("")
        private set
    var history by mutableStateOf<List<SentMessage>>(emptyList())
        private set
    val locked get() = publishing || sending
    val preview get() = input.render(monitor.reading)
    val problem get() = problemFor(input)
    fun problemFor(value: ChatText) = when {
        value.telemetry && !monitor.ready -> "连接 Quest 后即可发送监控数据。"
        value.telemetry && !monitor.fresh -> "等待新的头显数据。"
        else -> textProblem(value.render(monitor.reading))
    }
    private var job: Job? = null
    private var sendingTelemetry = false

    fun edit(value: ChatText) {
        // A browser can start a broadcast between rendering a phone control and its click.
        if (locked || input == value) return
        val previous = input
        input = value
        revision++
        output = ""
        if (previous.copy(plain = value.plain) != value) prefs.edit {
            putBoolean("useTelemetry", value.telemetry)
            putString("template", value.template)
            putInt("interval", value.seconds)
            putBoolean("sound", value.sound)
        }
    }

    fun send(mode: Delivery): Boolean {
        return send(input, mode, consumeDraft = true)
    }

    fun sendPhrase(phrase: String): Boolean {
        return send(input.copy(telemetry = false, plain = phrase), Delivery.POST, consumeDraft = false)
    }

    private fun send(source: ChatText, mode: Delivery, consumeDraft: Boolean): Boolean {
        if (locked || problemFor(source).isNotEmpty()) return false
        val address = osc.target.endpoint ?: return false
        output = ""
        sendingTelemetry = source.telemetry
        publishing = mode == Delivery.REPEAT
        sending = true
        changed()
        if (!sending) return false
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                do {
                    val text = if (source.telemetry && !monitor.fresh) null
                        else processor.process(source.render(monitor.reading))
                    ensureActive()
                    if (text == null || source.telemetry && !monitor.fresh) {
                        sending = false
                        output = "采样中断，已暂停发送。"
                    } else {
                        sending = true
                        val error = textProblem(text)
                        if (error.isNotEmpty()) {
                            output = error
                            break
                        }
                        withContext(Dispatchers.IO) {
                            ensureActive()
                            Chatbox.send(address, text, mode != Delivery.DRAFT, source.sound)
                        }
                        if (mode == Delivery.POST && !source.telemetry) {
                            history = (history + SentMessage(System.nanoTime(), text)).takeLast(100)
                        }
                        // Only a completed one-off manual post consumes the draft. Invalidate
                        // stale browser edits just as for a clear performed on the phone.
                        if (consumeDraft && mode == Delivery.POST && !source.telemetry && input == source) {
                            input = source.copy(plain = "")
                            revision++
                        }
                        sending = false
                        output = when (mode) {
                            Delivery.REPEAT -> "每 ${source.seconds} 秒广播 · 后台继续发送"
                            Delivery.POST -> "已发送一次，请在游戏里查看。"
                            Delivery.DRAFT -> "已发出填入请求，请在游戏里确认。"
                        }
                    }
                    if (publishing) delay(source.seconds * 1000L)
                } while (publishing && isActive)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                output = "文字处理或发送失败，请检查网络和 OSC 目标。"
            } finally {
                if (job === coroutineContext.job) {
                    sending = false
                    publishing = false
                    sendingTelemetry = false
                    job = null
                    changed()
                }
            }
        }
        job?.start()
        return true
    }

    fun telemetryDisconnected() {
        if (!sendingTelemetry || !locked) return
        val repeating = publishing
        stop()
        output = if (repeating) "头显连接中断，监控广播已停止。恢复连接后请手动开启。"
            else "头显连接中断，请重新确认发送结果。"
    }

    fun stop() {
        job?.cancel()
        job = null
        sending = false
        publishing = false
        sendingTelemetry = false
        output = ""
        changed()
    }
}
