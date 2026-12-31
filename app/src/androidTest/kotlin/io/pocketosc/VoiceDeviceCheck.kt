package io.pocketosc

import android.Manifest
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import io.pocketosc.chat.Chatbox
import io.pocketosc.chat.textProblem
import io.pocketosc.network.CaptionRoute
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscDevice
import io.pocketosc.network.OscDiscovery
import io.pocketosc.network.OscService
import io.pocketosc.network.OscTarget
import io.pocketosc.translation.AudioSource
import io.pocketosc.translation.GameMic
import io.pocketosc.translation.Segmenter
import io.pocketosc.translation.TranslationOptions
import io.pocketosc.translation.VoiceStreamPhase
import io.pocketosc.translation.loadOfflineBenchmarkAudio
import io.pocketosc.translation.voiceCaptureLock
import io.pocketosc.web.webRequest
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** Real foreground service, models and UDP output. Only the bundled synthetic PCM can enter capture. */
internal object VoiceDeviceCheck {
    internal class FixtureSource(private val pcm: ShortArray) : AudioSource {
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        val frames = AtomicInteger()
        val position = AtomicInteger(pcm.size)

        override fun open() { check(opens.incrementAndGet() == 1) }
        override fun close() { closes.incrementAndGet() }

        fun play() {
            check(opens.get() == 1 && closes.get() == 0)
            check(position.compareAndSet(pcm.size, 0))
        }

        override fun read(): ShortArray {
            SystemClock.sleep(Segmenter.FRAME_MS.toLong())
            val frame = ShortArray(Segmenter.FRAME_SAMPLES)
            val start = position.get()
            if (start < pcm.size) {
                val end = minOf(start + frame.size, pcm.size)
                pcm.copyInto(frame, startIndex = start, endIndex = end)
                position.set(end)
            }
            frames.incrementAndGet()
            return frame
        }
    }

    internal fun DatagramSocket.caption(timeoutMs: Long): String? {
        soTimeout = timeoutMs.coerceAtLeast(1).toInt()
        val packet = DatagramPacket(ByteArray(1024), 1024)
        try { receive(packet) } catch (_: SocketTimeoutException) { return null }
        val fields = String(packet.data, 0, packet.length, Charsets.UTF_8).split('\u0000').filter(String::isNotEmpty)
        check(packet.address == localAddress && packet.length % 4 == 0 && fields.size == 3 &&
            fields[0] == "/chatbox/input" && fields[1] == ",sTF" && textProblem(fields[2]).isEmpty()) {
            "Expected a silent OSC chatbox post from this device"
        }
        return fields[2]
    }

    /** Exercise real LAN binding, including VPN policy, without sending anything off this phone. */
    @Suppress("DEPRECATION")
    @JvmStatic fun route(test: Instrumentation, results: Bundle) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        val manager = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
        results.putBoolean("vpn", manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true)
        val (network, local) = checkNotNull(manager.allNetworks.firstNotNullOfOrNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@firstNotNullOfOrNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
                !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return@firstNotNullOfOrNull null
            manager.getLinkProperties(network)?.linkAddresses?.firstOrNull {
                it.address is Inet4Address && it.address.isSiteLocalAddress && it.prefixLength in 1..30
            }?.let { network to it.address }
        }) { "Connect the test device to a private IPv4 LAN" }
        // The synthetic neighbor is only for route selection. Both packets go to our own address.
        val peer = InetAddress.getByAddress(local.address.apply { this[3] = (this[3].toInt() xor 3).toByte() }) as Inet4Address
        val route = CaptionRoute(app) { error(it) }
        DatagramSocket(0, local).use { socket ->
            val target = InetSocketAddress(local, socket.localPort)
            Chatbox.send(target, "manual", true)
            check(socket.caption(2_000) == "manual")
            results.putString("manual", "PASS")
            val device = OscDevice("VRChat", OscTarget(peer.hostAddress!!), OscService.UDP, network)
            for (source in listOf(null, device)) {
                val message = if (source == null) "caption" else "discovered"
                try {
                    val bind = checkNotNull(route.open(peer, source)).bind
                    check(Chatbox.send(target, message, true, false, bind) { send -> send(); true })
                    check(socket.caption(2_000) == message)
                    results.putString(message, "PASS")
                } finally { route.close() }
            }
            check(socket.caption(250) == null) { "Duplicate caption" }
        }
    }

    /** Opt-in, read-only test against a running VRChat client. No recording or chat posts. */
    @JvmStatic fun gameMic(test: Instrumentation, host: String, results: Bundle) = runBlocking {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        val peer = OscTarget(host).endpoint?.address as Inet4Address
        check(peer.isSiteLocalAddress || host == LOCAL_OSC_HOST)
        withContext(Dispatchers.Main) {
            val discovery = OscDiscovery(app, this) {}
            var disconnected = false
            val route = CaptionRoute(app) { disconnected = true }
            try {
                discovery.start()
                withTimeout(15_000) {
                    while (discovery.searching || discovery.devices.none { it.target.host == host && it.queryPort != null }) delay(100)
                }
                val device = discovery.devices.single { it.target.host == host && it.queryPort != null }
                check((device.localAddress != null) == peer.isLoopbackAddress)
                results.putBoolean("sameDevice", peer.isLoopbackAddress)
                results.putInt("oscPort", device.target.port)
                if (peer.isLoopbackAddress) {
                    val manual = checkNotNull(route.open(peer, null))
                    check(manual.readMuted(device.target) { discovery.devices } != null) { "Manual loopback lost OSCQuery" }
                    results.putString("manualLoopback", "PASS")
                    route.close()
                }
                val connection = checkNotNull(route.open(peer, device))
                var valid = 0
                var changes = 0
                var previous: Boolean? = null
                repeat(40) {
                    val muted = connection.readMuted(device.target) { discovery.devices }
                    if (muted != null) {
                        if (previous != null && previous != muted) changes++
                        previous = muted
                        valid++
                    }
                    delay(180)
                }
                results.putInt("validReadings", valid)
                results.putInt("changes", changes)
                check(!disconnected && valid >= 38) { "Unstable VRChat microphone status" }
            } finally {
                route.close()
                discovery.stop()
            }
        }
    }

    internal fun captionLock(test: Instrumentation): Boolean {
        val result = test.uiAutomation.executeShellCommand("dumpsys power | grep 'PocketOSC:captions'")
        return ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader().useLines { lines ->
            lines.any { "PARTIAL_WAKE_LOCK" in it && "PocketOSC:captions" in it }
        }
    }

    @JvmStatic fun run(test: Instrumentation, settings: String, results: Bundle, pico: Boolean, longRun: Boolean) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        // Android still requires this grant to promote the microphone foreground service.
        check(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val loopback = InetAddress.getByName(LOCAL_OSC_HOST)
        check(loopback.isLoopbackAddress)
        val source = FixtureSource(runBlocking { loadOfflineBenchmarkAudio(app) })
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
            val prefs = app.getSharedPreferences(settings, Context.MODE_PRIVATE)
            check(prefs.edit().clear().putBoolean("oscAutomatic", false)
                .putString("address", target.host).putString("port", target.port.toString()).commit())
            fun launchWindow() = test.startActivitySync(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            var activity = launchWindow()
            val session = activity.tools
            val notice = {
                ui { session.voiceNotice.ifEmpty { session.voice?.status.orEmpty() } }
                    .ifEmpty { "Missing synthetic voice output" }
            }
            try {
                await(90_000, { "Install and verify speech and translation models in .check" }) { ui { session.speechReady } }
                val voice = ui {
                    check(session.screen === activity && session.osc.target == target && session.voice == null)
                    if (pico) activity.deviceProfile = DeviceProfile.PICO
                    val choices = TranslationOptions(targets = listOf("zh"), showOriginal = false)
                    check(session.setCaptionOptions(choices))
                    session.ui.page = Page.CAPTIONS
                    session.startVoice(target, choices, source = source)
                    checkNotNull(session.voice) { session.voiceNotice }
                }
                await(reason = notice) { ui { session.voice === voice && voice.captureReady } }
                val started = SystemClock.elapsedRealtime()
                results.putString("voiceBackend", ui { session.speechBackend.name })
                val ticket = ui {
                    check(session.targetLocked && !session.setTarget(OscTarget()))
                    session.voiceTicket.also { check(it != 0L) }
                }
                if (pico) {
                    ui { activity.finish() }
                    await(reason = { "Activity is still visible" }) { ui { session.screen == null } }
                }
                fun playAndCheck(): Long {
                    check(ui { session.voice === voice && voice.captureReady && session.voiceTicket == ticket }, notice)
                    val playedAt = System.nanoTime() / 1_000_000
                    source.play()
                    val text = checkNotNull(socket.caption(18_000), notice)
                    val elapsed = System.nanoTime() / 1_000_000 - playedAt
                    check("蓝" in text && "等" in text && !text.contains("portal", ignoreCase = true)) {
                        "Expected the Chinese translation of the synthetic English phrase"
                    }
                    await(reason = notice) { ui {
                        session.voice === voice && session.lastVoiceCaption == text && voice.captionCapturedAt >= playedAt &&
                            voice.stream.phase == VoiceStreamPhase.FINAL && voice.transcript.contains("blue", ignoreCase = true)
                    } }
                    return elapsed
                }

                // The socket only receives. No OSC game event or OSCQuery reply ever starts or extends capture.
                results.putLong("voiceFirstCaptionMs", playAndCheck())
                val beforeSilence = source.frames.get()
                // Run past the original 30-minute CPU lock with no window and no further user action.
                val interval = if (longRun) 31 * 60_000L else 13_000L
                if (longRun) check(captionLock(test)) { "No active caption wake lock" }
                val quietMs = (started + interval - SystemClock.elapsedRealtime()).coerceAtLeast(500)
                check(socket.caption(quietMs) == null) { "Silence produced a duplicate caption" }
                check(source.frames.get() > beforeSilence) { "Capture stalled during silence" }
                val secondStart = SystemClock.elapsedRealtime() - started
                check(secondStart > interval - 1_000L)
                if (longRun) {
                    check(captionLock(test)) { "Caption wake lock expired" }
                    val read = source.frames.get() - beforeSilence
                    check(read * Segmenter.FRAME_MS >= quietMs * 8 / 10) { "Long pause in synthetic capture" }
                    results.putString("wakeLockRenewed", "PASS")
                }
                results.putLong("voiceSecondStartMs", secondStart)
                results.putLong("voiceSecondCaptionMs", playAndCheck())
                if (pico) {
                    check(ui { session.screen == null && ticket == session.voiceTicket && session.voice === voice })
                    activity = launchWindow()
                    await(reason = notice) { ui { session.screen === activity && session.voice === voice } }
                    results.putString("backgroundOffline", "PASS")
                }

                // Stop in the middle of a third utterance while it still has unprocessed speech.
                source.play()
                await(reason = notice) { source.position.get() in 16_000..32_000 && ui { voice.level > 0f } }
                ui {
                    check(session.voice === voice && session.voiceTicket == ticket && voice.captureReady)
                    session.stopVoice()
                    check(session.voice == null && session.voiceTicket == 0L && !session.targetLocked)
                    check(!voice.captureReady && voice.pages.isEmpty() && voice.stream.text.isEmpty() && voice.transcript.isEmpty())
                }
                await(reason = { "Synthetic source or capture lock was not released" }) {
                    source.closes.get() == 1 && !voiceCaptureLock.isLocked
                }
                val frames = source.frames.get()
                check(socket.caption(5_000) == null) { "A tail caption escaped after stop" }
                check(source.opens.get() == 1 && source.closes.get() == 1 && source.frames.get() == frames)
                if (longRun) check(!captionLock(test)) { "Caption wake lock still held after stop" }
                check(ui { session.voice == null && session.lastVoiceCaption.isEmpty() })
                results.putInt("voiceReadFrames", frames)
                // A loopback target has no discovered game. The follow switch must keep even a
                // complete fixture out of recognition while the phone service is running.
                val unknown = FixtureSource(runBlocking { loadOfflineBenchmarkAudio(app) })
                val waiting = ui {
                    session.followGameMic(true)
                    check(session.followGameMic)
                    session.startVoice(target, session.captionOptions, source = unknown)
                    checkNotNull(session.voice) { session.voiceNotice }
                }
                await(reason = notice) { ui { waiting.captureReady && waiting.gameMic == GameMic.WAITING } }
                ui {
                    session.followGameMic(false)
                    check(session.followGameMic)
                    val state = session.webRequest(JSONObject().put("action", "state")).getJSONObject("voice")
                    check(state.getBoolean("active") && state.getBoolean("capturing") && state.getBoolean("followGameMic"))
                    check(state.getString("gameMic") == "WAITING" && state.getString("caption").isEmpty())
                    check(!state.has("level") && !state.has("transcript"))
                    val blocked = session.webRequest(JSONObject().put("action", "followGameMic")
                        .put("previous", true).put("enabled", false))
                    check(blocked.getString("error") == "请先停止翻译再修改字幕设置。" && session.followGameMic)
                }
                unknown.play()
                check(socket.caption(4_500) == null) { "Caption sent without any game mic status" }
                check(unknown.frames.get() >= 150)
                ui {
                    check(session.voice === waiting && waiting.captureReady && waiting.gameMic == GameMic.WAITING)
                    check(waiting.transcript.isEmpty() && waiting.level == 0f && session.lastVoiceCaption.isEmpty())
                    session.stopVoice()
                    session.followGameMic(false)
                    check(!session.followGameMic)
                }
                await(reason = { "Waiting capture was not released" }) { unknown.closes.get() == 1 && !voiceCaptureLock.isLocked }
                results.putString("unknownGameMic", "PASS")
                results.putString("voiceCapture", "PASS")
            } finally {
                ui { session.stopAll(); activity.finish() }
                test.waitForIdleSync()
                prefs.edit().clear().commit()
            }
        }
    }
}
