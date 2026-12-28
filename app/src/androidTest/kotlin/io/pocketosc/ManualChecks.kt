package io.pocketosc

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import io.pocketosc.chat.Delivery
import io.pocketosc.chat.fields
import io.pocketosc.chat.textProblem
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.translation.*
import io.pocketosc.translation.MT_COMPONENT
import io.pocketosc.web.webRequest
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Real CPU inference. No downloading, no microphone and no destination other than loopback. */
internal object ManualChecks {
    /** Synthetic transcripts only. Keep the optional window on the same loopback session. */
    @JvmStatic fun voice(test: Instrumentation, settings: String, results: Bundle, foreground: Boolean) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()
        DatagramSocket(0, InetAddress.getByName(LOCAL_OSC_HOST)).use { udp ->
            val prefs = app.getSharedPreferences(settings, Context.MODE_PRIVATE)
            prefs.edit().clear().putString("address", LOCAL_OSC_HOST).putString("port", udp.localPort.toString()).commit()
            val owner = if (foreground) test.startActivitySync(
                Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as MainActivity else null
            val tools = ui { PocketSession.get(app, settings) }
            val chat = tools.chat
            fun receive(ms: Int = 4_000): List<String>? {
                udp.soTimeout = ms
                val packet = DatagramPacket(ByteArray(1024), 1024)
                return try {
                    udp.receive(packet)
                    String(packet.data, 0, packet.length, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }
                } catch (_: SocketTimeoutException) { null }
            }
            fun expect(text: String, sound: Boolean = false) {
                val packet = checkNotNull(receive()) { "No packet for $text" }
                check(packet == listOf("/chatbox/input", if (sound) ",sTT" else ",sTF", text)) { "Unexpected packet for $text" }
            }
            fun idle() {
                val deadline = SystemClock.elapsedRealtime() + 4_000
                while (ui { chat.locked }) {
                    check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for a voice post" }
                    SystemClock.sleep(20)
                }
            }
            try {
                check(ui { tools.screen === owner && tools.osc.target == OscTarget(LOCAL_OSC_HOST, udp.localPort) })
                ui { chat.editManual("保留现有草稿", false) }
                val initial = ui { chat.speechDraft("")!! }
                val held = AtomicBoolean(true)
                val live = ui {
                    chat.speechPublication(held::get) { _, _ -> }.also { it.offer(initial.copy(text = "请在这")) }
                }
                expect("请在这")
                ui { live.offer(initial.copy(text = "旧的节流页")) }
                SystemClock.sleep(250)
                ui { live.offer(initial.copy(text = "最新的实时内容")) }
                expect("最新的实时内容")
                ui {
                    live.offer(initial.copy(text = "此结果不应外发"))
                    held.set(false)
                    live.close()
                    check(chat.postSpeech(initial, "请在这里等我。", live) { error("Unexpected failure") })
                }
                expect("请在这里等我。")
                idle()
                check(ui { chat.input.plain == "保留现有草稿" && chat.history.single().text == "请在这里等我。" })

                val same = ui {
                    chat.speechPublication({ true }) { _, _ -> }.also { it.offer(initial.copy(text = "同一句")) }
                }
                expect("同一句")
                ui { check(chat.postSpeech(initial, "同一句", same) { error("Unexpected failure") }) }
                idle()
                check(receive(420) == null) { "Identical final text was sent again" }
                check(ui { chat.history.last().text == "同一句" })

                val newer = ui {
                    chat.edit(chat.input.copy(sound = true))
                    val snapshot = chat.speechDraft("")!!
                    live.offer(initial.copy(text = "上一次的录音"))
                    val current = chat.speechPublication({ true }) { _, _ -> }
                    current.offer(snapshot.copy(text = "下一次"))
                    current to snapshot
                }
                expect("下一次")
                ui { check(chat.postSpeech(newer.second, "下一次", newer.first) { error("Unexpected failure") }) }
                expect("下一次", sound = true)
                idle()

                ui {
                    val snapshot = chat.speechDraft("")!!
                    val cancelled = chat.speechPublication({ false }) { _, _ -> }
                    cancelled.offer(snapshot.copy(text = "录音已撤销"))
                    cancelled.close()
                    chat.editManual("网页的新草稿", false)
                    check(!chat.postSpeech(snapshot, "配置已失效", null) { error("Unexpected failure callback") })
                }
                check(receive(350) == null) { "Cancelled or stale content escaped" }
                check(ui { chat.history.size == 3 && chat.input.plain == "网页的新草稿" })
                // The final utterance uses the configured split schedule, never the editor's private draft.
                val sentence = "按住说话。".repeat(35)
                val spokenPages = PagePlanner.manual(sentence).map { it.text }
                check(spokenPages.size == 2)
                val snapshot = ui {
                    chat.enableSplit(true)
                    check(chat.configureSplit(3, 2))
                    checkNotNull(chat.speechDraft(""))
                }
                ui { check(chat.postSpeech(snapshot, sentence, null) { error("Unexpected speech failure") }) }
                expect(spokenPages.first(), sound = true)
                val interruptDeadline = SystemClock.elapsedRealtime() + 1_500
                while (!ui { chat.interruptible }) {
                    check(SystemClock.elapsedRealtime() < interruptDeadline)
                    SystemClock.sleep(10)
                }
                ui {
                    check(!chat.blocksInput && chat.locked)
                    check(chat.postSpeech(snapshot, "接下来的新消息", null) { error("Replacement failed") })
                }
                expect("接下来的新消息", sound = true)
                idle()
                check(receive(3_300) == null) { "An interrupted speech page escaped" }
                check(ui {
                    chat.input.plain == "网页的新草稿" && chat.history.size == 4 &&
                        chat.history.last().text == "接下来的新消息"
                })
                results.putString("manualSpeech", "PASS")
            } finally {
                ui { tools.stopAll(); owner?.finish() }
                if (owner != null) test.waitForIdleSync()
                prefs.edit().clear().commit()
            }
        }
    }

    /** Explicit local opt-in: pre-stage one PCM fixture, do not print or persist its contents. */
    @JvmStatic fun speech(test: Instrumentation, results: Bundle) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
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
            val translator = GgufTranslator(repository, owner)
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
        check(app.packageName == "io.pocketosc.check")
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
                val browser = "e".repeat(32)
                ui {
                    chat.editManual("未公开的旧草稿", false)
                    chat.startWebLive(browser)
                    check(chat.liveWeb)
                    chat.edit(chat.input.copy(seconds = 3), realtime = true)
                }
                // Enabling a browser or changing only metadata must not emit the old text.
                udp.soTimeout = 850
                try {
                    udp.receive(DatagramPacket(ByteArray(1024), 1024))
                    error("Web options published an existing draft")
                } catch (_: SocketTimeoutException) { }
                ui { chat.edit(chat.input.copy(plain = "新的网页输入"), realtime = true) }
                check(receive(",sTF") == "新的网页输入")
                ui {
                    chat.stopWebLive(browser, chat.webLiveEpoch)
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

                fun configure(revision: Long, seconds: Int, cycles: Int): JSONObject = tools.webRequest(
                    JSONObject().put("action", "configureSplit").put("revision", revision)
                        .put("seconds", seconds).put("cycles", cycles)
                )
                fun webPost(text: String, revision: Long): JSONObject = tools.webRequest(
                    JSONObject().put("action", "post").put("revision", revision)
                        .put("address", LOCAL_OSC_HOST).put("port", udp.localPort)
                        .put("telemetry", false).put("plain", text).put("template", chat.input.template)
                        .put("seconds", chat.input.seconds).put("sound", chat.input.sound)
                )
                fun awaitPages() {
                    val until = SystemClock.elapsedRealtime() + 1_500
                    while (!ui { chat.interruptible }) {
                        check(SystemClock.elapsedRealtime() < until) { "Sent group did not become interruptible" }
                        SystemClock.sleep(10)
                    }
                }
                val longText = "测试🌍".repeat(40)
                ui {
                    val revision = chat.revision
                    check(chat.split && chat.splitSeconds == 5 && chat.splitCycles == 1)
                    check(configure(revision, 1, 2).has("error") && configure(revision, 3, 6).has("error"))
                    val updated = configure(revision, 3, 2)
                    check(updated.getInt("splitSeconds") == 3 && updated.getInt("splitCycles") == 2)
                    check(!updated.getBoolean("interruptible") && updated.getLong("revision") == revision + 1)
                    check(configure(revision, 5, 1).has("error"))
                    check(prefs.getInt("splitSeconds", -1) == 3 && prefs.getInt("splitCycles", -1) == 2)
                    chat.editManual(longText, false)
                    check(!chat.send(Delivery.DRAFT) && !chat.send(Delivery.REPEAT))
                    check(chat.sendFrom(false, Delivery.POST))
                    check(chat.busyManual && chat.locked && !chat.publishing)
                }
                val first = SystemClock.elapsedRealtime()
                var previous = 0L
                repeat(4) { index ->
                    val packet = receive(if (index % 2 == 0) ",sTT" else ",sTF")
                    check(packet == pages[index % 2])
                    val at = SystemClock.elapsedRealtime()
                    if (index > 0) check(at - previous >= 2_850) { "Next split page arrived early" }
                    previous = at
                    if (index == 0) {
                        awaitPages()
                        ui {
                            check(chat.locked && !chat.blocksInput && tools.targetLocked)
                            check(chat.input.plain.isEmpty() && chat.pageRestoreRevision == chat.revision)
                            check(!chat.send(Delivery.POST)) { "The first page left the entire old message in the editor" }
                            check(!tools.setTarget(OscTarget()) && !chat.send(Delivery.REPEAT))
                            check(configure(chat.revision, 15, 5).has("error"))
                            chat.editManual("保留我的下一条", false)
                            check(chat.pageRestoreRevision < 0)
                        }
                    }
                }
                results.putLong("manualCycleMs", previous - first)
                idle()
                ui {
                    check(!chat.interruptible && chat.history.size == 5 && chat.history.last().text == longText)
                    check(chat.input.plain == "保留我的下一条")
                    check(!webPost(longText, chat.revision).has("error"))
                }
                check(receive(",sTT") == pages.first())
                awaitPages()
                ui {
                    check(chat.input.plain.isEmpty() && chat.pageRestoreRevision == chat.revision)
                    check(webPost("过期的网页草稿", chat.revision - 1).has("error") && chat.interruptible)
                    check(!webPost("网页打断", chat.revision).has("error"))
                }
                check(receive(",sTT", 2_000) == "网页打断")
                idle()
                ui {
                    check(chat.history.size == 6 && chat.history.last().text == "网页打断")
                    chat.editManual(longText, false)
                    check(chat.send(Delivery.POST))
                }
                check(receive(",sTT") == pages.first())
                awaitPages()
                ui {
                    chat.editManual("没有发出的草稿", false)
                    check(chat.sendPhrase("常用语打断"))
                }
                check(receive(",sTT", 2_000) == "常用语打断")
                idle()
                ui {
                    check(chat.input.plain == "没有发出的草稿" && chat.history.size == 7)
                    chat.editManual(longText, false)
                    chat.startWebLive(browser)
                    check(chat.liveWeb && chat.send(Delivery.POST))
                }
                check(receive(",sTT") == pages.first())
                awaitPages()
                ui {
                    fun cancel(ticket: String) = tools.webRequest(
                        JSONObject().put("action", "cancelPages").put("ticket", ticket)
                    )
                    val ticket = chat.pageTicket
                    check(ticket.isNotEmpty() && cancel(ticket + "0").has("error") && chat.interruptible)
                    val reply = cancel(ticket)
                    check(!reply.getBoolean("interruptible") && reply.getString("pageTicket").isEmpty())
                    check(reply.getBoolean("live") && chat.liveWeb && !chat.locked)
                    check(chat.input.plain == longText && chat.history.size == 7 && chat.pageRestoreRevision < 0)
                    chat.setLive(false)
                }
                udp.soTimeout = 3_300
                try {
                    udp.receive(DatagramPacket(ByteArray(1024), 1024))
                    error("An interrupted group continued or a single page repeated")
                } catch (_: SocketTimeoutException) { }
                results.putString("manualPaging", "PASS")
            } finally {
                ui { tools.stopAll() }
                prefs.edit().clear().commit()
            }
        }
    }
}
