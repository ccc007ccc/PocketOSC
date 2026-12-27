package io.pocketfbt

import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import io.pocketfbt.translation.MT_COMPONENT
import io.pocketfbt.translation.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.FutureTask

/** Real CPU inference. No downloading, no microphone and no destination other than loopback. */
internal object ManualChecks {
    /** Explicit local opt-in: pre-stage one PCM fixture, do not print or persist its contents. */
    @JvmStatic fun speech(test: Instrumentation, results: Bundle) {
        val app = test.targetContext
        check(app.packageName == "io.pocketfbt.check")
        val repository = AppComponents.get(app)
        val owner = CoroutineScope(SupervisorJob())
        val source = File(app.cacheDir, "test-asr.pcm")
        try {
            check(source.length() in 2..16 * 32_000 && source.length() % 2 == 0L)
            val bytes = source.readBytes()
            check(source.delete())
            val pcm = ShortArray(bytes.size / 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
            check(repository[ASR_COMPONENT].inspect().ready && repository[MT_COMPONENT].inspect().ready)
            val recognizer = QwenRecognizer(repository, owner)
            val translator = HyTranslator(repository, owner)
            runBlocking {
                val segment = AudioSegment(1, 1, 0, pcm.size / 16L, pcm, 0, AudioSegment.End.MUTED)
                val start = SystemClock.elapsedRealtime()
                val transcript = recognizer.recognize(segment)
                val middle = SystemClock.elapsedRealtime()
                results.putString("lang", transcript.language)
                results.putInt("units", transcript.text.length)
                results.putLong("asrMs", middle - start)
                val translated = translator.translate(transcript, "en")
                results.putLong("mtMs", SystemClock.elapsedRealtime() - middle)
                results.putInt("translatedUnits", translated.length)
                check(translated.any { it in 'A'..'Z' || it in 'a'..'z' })
                val pages = PagePlanner.plan(listOf(TranslatedSentence(transcript, listOf(TranslationLine("en", translated)))), true, false)
                check(pages.isNotEmpty() && pages.all { textProblem(it.text).isEmpty() })
                results.putInt("pages", pages.size)
            }
        } finally { owner.cancel(); source.delete() }
    }
    @JvmStatic fun run(test: Instrumentation, settings: String, results: Bundle) {
        val app = test.targetContext
        check(app.packageName == "io.pocketfbt.check")
        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()
        DatagramSocket(0, InetAddress.getByName(LOCAL_OSC_HOST)).use { udp ->
            // A foreground activity may keep the instrumentation process alive. Its editor and
            // lifecycle must not own this loopback session, which drives the state directly.
            val sessionName = "$settings.manual"
            val prefs = app.getSharedPreferences(sessionName, Context.MODE_PRIVATE)
            prefs.edit().clear().putString("address", LOCAL_OSC_HOST).putString("port", udp.localPort.toString()).commit()
            val tools = ui { PocketSession.get(app, sessionName) }
            check(ui { tools.screen == null && tools.osc.target == OscTarget(LOCAL_OSC_HOST, udp.localPort) })
            val chat = tools.chat
            fun receive(tag: String, ms: Int = 15_000, discardLive: Boolean = false): String {
                val deadline = SystemClock.elapsedRealtime() + ms
                while (true) {
                    udp.soTimeout = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1).toInt()
                    val packet = DatagramPacket(ByteArray(1024), 1024)
                    try { udp.receive(packet) } catch (e: SocketTimeoutException) {
                        error("Missing $tag: ${ui { "${chat.output} (live=${chat.live}, page=${tools.ui.page}, destination=${tools.osc.target})" }}")
                    }
                    val fields = String(packet.data, 0, packet.length, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }
                    check(fields.size == 3 && fields[0] == "/chatbox/input" && textProblem(fields.last()).isEmpty()) {
                        "Unexpected packet: $fields"
                    }
                    if (discardLive && fields[1] == ",sTF" && SystemClock.elapsedRealtime() < deadline) continue
                    check(fields[1] == tag) { "Unexpected packet: $fields" }
                    return fields.last()
                }
            }
            fun idle() {
                val end = SystemClock.elapsedRealtime() + 3000
                while (ui { chat.locked }) {
                    check(SystemClock.elapsedRealtime() < end)
                    SystemClock.sleep(20)
                }
            }
            try {
                ui {
                    chat.edit(chat.input.copy(sound = true))
                    chat.enableSplit(true)
                    chat.editManual("已提交草稿", false)
                    chat.setLive(true)
                    check(chat.live && tools.targetLocked && !tools.setTarget(OscTarget()))
                    val revision = chat.revision
                    chat.editManual("组合输入", true)
                    check(chat.composing && chat.input.plain == "已提交草稿" && chat.revision == revision)
                    val prefsReply = tools.webRequest(org.json.JSONObject().put("action", "preferences")
                        .put("revision", revision).put("seconds", 3).put("sound", true))
                    check(!prefsReply.has("error") && prefsReply.getString("plain") == "已提交草稿" &&
                        prefsReply.getString("preview") == "已提交草稿" && prefsReply.getBoolean("phoneComposing"))
                    check(chat.composing && !chat.send(Delivery.POST))
                    chat.editManual("已提交草稿", false)
                    check(!chat.composing && chat.input.plain == "已提交草稿")
                }
                SystemClock.sleep(550)
                ui {
                    chat.editManual("过时", false)
                    chat.editManual("实时预览", false)
                }
                check(receive(",sTF") == "实时预览")
                ui {
                    check(chat.history.isEmpty())
                    check(!chat.send(Delivery.REPEAT))
                    chat.setLive(false)
                    chat.editManual("测试🌍".repeat(40), false)
                    check(chat.send(Delivery.POST))
                    chat.editManual("下一条草稿", false)
                }
                val pages = listOf(receive(",sTT"), receive(",sTF"))
                check(pages.mapIndexed { i, text -> text.removePrefix("${i + 1}/2 ") }.joinToString("") == "测试🌍".repeat(40))
                idle()
                check(ui { chat.history.size == 1 && chat.input.plain == "下一条草稿" })
                results.putString("manual", "PASS")
                val limit = SystemClock.elapsedRealtime() + 20_000
                while (ui { tools.components.checking } && SystemClock.elapsedRealtime() < limit) SystemClock.sleep(100)
                check(ui { chat.translationReady }) { "Install the pinned Hy-MT3 model in .check first: ${ui { tools.components[MT_COMPONENT].phase }}" }
                val start = SystemClock.elapsedRealtime()
                ui {
                    chat.configureTranslation("en", false)
                    chat.enableTranslation(true)
                    chat.editManual("请在镜子前等我。", false)
                    check(chat.translate && chat.send(Delivery.POST))
                    chat.editManual("不要清空这条。", false)
                }
                val cold = receive(",sTT", 45_000)
                results.putLong("coldMs", SystemClock.elapsedRealtime() - start)
                results.putString("english", cold)
                check(cold.contains("mirror", true) && cold.contains("wait", true)) { "Unexpected translation: $cold" }
                idle()
                check(ui { chat.history.last().text == cold && chat.input.plain == "不要清空这条。" })
                val next = SystemClock.elapsedRealtime()
                ui {
                    chat.editManual("请在蓝色传送门旁边等我五分钟。", false)
                    chat.setLive(true)
                }
                SystemClock.sleep(550) // accept the same draft while MT is in progress
                ui { check(chat.send(Delivery.POST)) }
                val warm = receive(",sTT", discardLive = true)
                results.putLong("liveToFinalMs", SystemClock.elapsedRealtime() - next)
                results.putString("english2", warm)
                check(warm.contains("blue", true) && warm.contains("minute", true)) { "Unexpected live translation: $warm" }
                idle()
                ui {
                    check(chat.history.size == 3 && chat.input.plain.isEmpty())
                    chat.enableTranslation(false)
                    check(!chat.live)
                    val ticket = "f".repeat(32)
                    val epoch = chat.webLiveEpoch
                    chat.editManual("测试🌍".repeat(40), false)
                    check(chat.mayStartWebLive(ticket, epoch))
                    chat.startWebLive(ticket)
                    val draftRevision = chat.draftRevision
                    check(chat.send(Delivery.POST) && chat.busyManual)
                    chat.stopWebLive(ticket, epoch)
                    check(!chat.live && chat.busyManual && chat.draftRevision == draftRevision)
                }
                check(receive(",sTT").startsWith("1/2 "))
                check(receive(",sTF").startsWith("2/2 "))
                idle()
                check(ui { chat.history.size == 4 && chat.input.plain.isEmpty() })
            } finally {
                ui { tools.stopAll() }
                prefs.edit().clear().commit()
            }
        }
    }
}
