package io.pocketfbt

import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import io.pocketfbt.translation.MT_COMPONENT
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.FutureTask

/** Real CPU inference. No downloading, no microphone and no destination other than loopback. */
internal object ManualChecks {
    @JvmStatic fun run(test: Instrumentation, settings: String, results: Bundle) {
        val app = test.targetContext
        check(app.packageName == "io.pocketfbt.check")
        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()
        DatagramSocket(0, InetAddress.getByName(LOCAL_OSC_HOST)).use { udp ->
            val prefs = app.getSharedPreferences(settings, Context.MODE_PRIVATE)
            prefs.edit().clear().putString("address", LOCAL_OSC_HOST).putString("port", udp.localPort.toString()).commit()
            val tools = ui { PocketSession.get(app, settings) }
            val chat = tools.chat
            fun receive(tag: String, ms: Int = 15_000): String {
                udp.soTimeout = ms
                val packet = DatagramPacket(ByteArray(1024), 1024)
                try { udp.receive(packet) } catch (e: SocketTimeoutException) {
                    error("Missing $tag: ${ui { chat.output }}")
                }
                val fields = String(packet.data, 0, packet.length, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }
                check(fields.size == 3 && fields[0] == "/chatbox/input" && fields[1] == tag) { "Unexpected packet: $fields" }
                return fields.last().also { check(textProblem(it).isEmpty()) }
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
                    chat.setLive(true)
                    check(chat.live && tools.targetLocked && !tools.setTarget(OscTarget()))
                    chat.editManual("组合输入", true)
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
                val warm = receive(",sTT")
                results.putLong("liveToFinalMs", SystemClock.elapsedRealtime() - next)
                results.putString("english2", warm)
                check(warm.contains("blue", true) && warm.contains("minute", true)) { "Unexpected live translation: $warm" }
                idle()
                ui {
                    check(chat.history.size == 3 && chat.input.plain.isEmpty())
                    chat.enableTranslation(false)
                    check(!chat.live)
                }
            } finally { ui { tools.stopAll() } }
        }
    }
}
