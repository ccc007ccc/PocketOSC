package io.pocketosc

import android.app.Instrumentation
import android.content.Context
import android.os.SystemClock
import io.pocketosc.chat.*
import io.pocketosc.heart.*
import io.pocketosc.network.OscSettings
import io.pocketosc.network.OscTarget
import io.pocketosc.quest.QuestMonitor
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlinx.coroutines.*

/** Synthetic HRS notifications through the production monitor, chat session and loopback OSC socket. */
internal object HeartChecks {
    private class Radio : HeartRadio, HeartRadio.Device {
        override val label = "Fixture"
        lateinit var found: (HeartRadio.Device) -> Unit
        lateinit var measure: (Int?) -> Unit
        lateinit var disconnect: () -> Unit
        var closed = 0
        var problem: HeartStatus? = null
        override fun unavailable() = problem
        override fun scan(found: (HeartRadio.Device) -> Unit, failed: () -> Unit): Closeable {
            this.found = found
            return Closeable { closed++ }
        }
        override fun connect(measurement: (Int?) -> Unit, lost: () -> Unit): Closeable {
            measure = measurement
            disconnect = lost
            return Closeable { closed++ }
        }
    }

    @JvmStatic fun run(test: Instrumentation) {
        val context = test.targetContext
        val prefs = context.getSharedPreferences("pocketosc.instrumentation.heart", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val radio = Radio()
        lateinit var chat: ChatSession
        val heart = HeartMonitor(radio, scope) { chat.heartDisconnected() }
        fun discover() {
            heart.scan()
            check(heart.scanning)
            radio.found(radio)
            check(!heart.running && heart.devices.single() === radio)
            heart.connect(heart.devices.single())
            check(!heart.scanning && heart.running && heart.devices.isEmpty())
            radio.found(radio)
            check(heart.devices.isEmpty())
        }
        try {
            DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { socket ->
                socket.soTimeout = 2000
                fun receive(expected: String) {
                    val packet = DatagramPacket(ByteArray(1024), 1024)
                    socket.receive(packet)
                    check(packet.data.copyOf(packet.length).contentEquals(Chatbox.packet(expected, true)))
                }
                test.runOnMainSync {
                    val osc = OscSettings(prefs)
                    osc.save(OscTarget("127.0.0.1", socket.localPort))
                    val adb = QuestMonitor(context, prefs, scope) {}
                    chat = ChatSession(prefs, scope, adb, osc, heartRate = { heart.bpm }) {}
                    radio.problem = HeartStatus.PERMISSION
                    heart.scan()
                    check(heart.status == HeartStatus.PERMISSION)
                    radio.problem = null
                    discover()
                    chat.edit(ChatText(true, HEART_TEMPLATE, seconds = 3))
                    check(!chat.sendFrom(true, Delivery.REPEAT))
                    radio.measure(heartRate(byteArrayOf(6, 76)))
                    check(chat.problem.isEmpty() && chat.problemFor(chat.input.edit(FULL_TEMPLATE)).isNotEmpty())
                    check(chat.sendFrom(true, Delivery.REPEAT))
                    chat.telemetryDisconnected()
                    check(chat.publishing)
                }
                receive("♥ 76 bpm")
                test.runOnMainSync {
                    radio.measure(null)
                    check(!chat.publishing && heart.bpm == null && heart.running)
                    radio.measure(80)
                    check(!chat.publishing && heart.bpm == 80)
                    check(chat.sendFrom(true, Delivery.REPEAT))
                }
                receive("♥ 80 bpm")
                test.runOnMainSync {
                    val old = radio.measure
                    val lost = radio.disconnect
                    lost()
                    check(!heart.running && !chat.publishing && radio.closed == 2)
                    discover()
                    old(99)
                    lost()
                    check(heart.running && heart.bpm == null)
                    radio.measure(98)
                    heart.leavePage()
                    check(heart.bpm == 98)
                    check(chat.sendFrom(true, Delivery.REPEAT))
                }
                receive("♥ 98 bpm")
                SystemClock.sleep(6400)
                test.runOnMainSync {
                    check(!chat.publishing && heart.bpm == null && heart.status == HeartStatus.WAITING)
                    chat.edit(ChatText(plain = "literal {hr}"))
                    check(chat.sendFrom(false, Delivery.REPEAT))
                    heart.stop()
                    check(chat.publishing)
                    check(radio.closed == 4)
                    chat.stop()
                }
            }
        } finally {
            test.runOnMainSync {
                heart.stop()
                scope.cancel()
            }
            prefs.edit().clear().commit()
        }
    }
}
