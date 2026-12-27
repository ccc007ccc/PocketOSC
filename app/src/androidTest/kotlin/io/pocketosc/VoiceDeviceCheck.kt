package io.pocketosc

import android.Manifest
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.translation.MUTE_ADDRESS
import io.pocketosc.translation.MicGate
import io.pocketosc.ui.notice
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.FutureTask

/** Explicit opt-in check. The only injected game state is muted, so no inference can start. */
internal object VoiceDeviceCheck {
    @JvmStatic fun run(test: Instrumentation, settings: String) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        check(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val loopback = InetAddress.getByName(LOCAL_OSC_HOST)
        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()
        fun await(timeoutMs: Long = 5_000, reason: () -> String, ready: () -> Boolean) {
            val until = SystemClock.elapsedRealtime() + timeoutMs
            while (!ready()) {
                check(SystemClock.elapsedRealtime() < until, reason)
                SystemClock.sleep(40)
            }
        }
        DatagramSocket(0, loopback).use { socket ->
            val target = OscTarget(LOCAL_OSC_HOST, socket.localPort)
            check(app.getSharedPreferences(settings, Context.MODE_PRIVATE).edit().clear()
                .putString("address", target.host).putString("port", target.port.toString()).commit())
            val activity = test.startActivitySync(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val session = activity.tools
            val notice = { ui { session.voiceNotice }.ifEmpty { "Unexpected microphone state" } }
            try {
                await(45_000, { "Install and verify both pinned models in .check before this test" }) { ui { session.speechReady } }
                ui {
                    check(session.osc.target == target && session.voice == null)
                    session.ui.page = Page.CAPTIONS
                    session.startVoice(target, session.captionOptions)
                }
                await(reason = notice) { ui {
                    session.voice?.state == MicGate.State.WAITING_FOR_STATUS && session.micProbe.ports != null
                } }
                val port = ui {
                    check(session.targetLocked && !session.setTarget(OscTarget()))
                    checkNotNull(session.micProbe.ports).udp
                }
                val packet = (MUTE_ADDRESS + "\u0000".repeat(4 - MUTE_ADDRESS.length % 4) + ",T\u0000\u0000").toByteArray()
                socket.send(DatagramPacket(packet, packet.size, loopback, port))
                await(reason = notice) { ui { session.voice?.state == MicGate.State.MUTED } }
                SystemClock.sleep(400)
                ui {
                    val voice = checkNotNull(session.voice)
                    check(voice.state == MicGate.State.MUTED && voice.pages.isEmpty())
                    session.stopVoice()
                    check(session.voice == null && session.micProbe.ports == null && !session.targetLocked)
                }
                socket.soTimeout = 350
                val unexpected = runCatching { socket.receive(DatagramPacket(ByteArray(1024), 1024)) }
                check(unexpected.exceptionOrNull() is java.net.SocketTimeoutException) { "Microphone test emitted an OSC chat packet" }
            } finally {
                ui { session.stopVoice(); activity.finish() }
            }
        }
    }
}
