package io.pocketosc

import android.app.Application
import android.app.Instrumentation
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import io.pocketosc.VoiceDeviceCheck.caption
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.sharing.*
import io.pocketosc.translation.*
import io.pocketosc.web.webRequest
import java.net.DatagramSocket
import java.net.InetAddress
import kotlinx.coroutines.*
import org.json.JSONObject

/** Independent sessions on one isolated app. The only accepted client is our own
 * socket on the Wi-Fi interface. No account, microphone, camera or real OSC target. */
internal object ModelSharingChecks {
    @JvmStatic fun run(test: Instrumentation, settings: String, mode: String, results: Bundle) = runBlocking {
        val app = test.targetContext.applicationContext as Application
        check(app.packageName == "io.pocketosc.check" && mode in setOf("empty", "models", "captions"))
        val guestName = "$settings.guest"
        val real = mode != "empty"
        val captions = mode == "captions"
        val guestScreen = mode != "models"
        val hostName = if (guestScreen) guestName else settings
        val prefs = app.getSharedPreferences(hostName, Context.MODE_PRIVATE)
        check(prefs.edit().clear().putString("speechBackend", "QNN").commit())
        val primary = test.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        suspend fun <T> ui(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }
        val secondary = ui { PocketSession(app, guestName) }
        val host = if (guestScreen) secondary else primary.tools
        val guest = if (guestScreen) primary.tools else secondary
        val server = host.sharing
        val client = guest.sharing
        suspend fun waitFor(why: String, timeout: Long = 12_000, ready: () -> Boolean) {
            check(withTimeoutOrNull(timeout) {
                while (!ui(ready)) delay(40)
                true
            } == true) { "$why host=${server.problem} guest=${client.problem} connections=${server.connections}" }
        }
        // Use the real settings, pairing and routing dialogs on the private display.
        suspend fun click(id: Int) {
            val label = primary.getString(id)
            fun find(node: AccessibilityNodeInfo?, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
                if (node == null || node.packageName != app.packageName) return null
                if (node.isVisibleToUser && match(node)) return node
                for (i in 0 until node.childCount) find(node.getChild(i), match)?.let { return it }
                return null
            }
            repeat(60) { attempt ->
                val root = test.uiAutomation.fixtureRoot(primary)
                var button = find(root) { it.text?.toString() == label || it.contentDescription?.toString() == label }
                while (button != null && !button.isClickable) button = button.parent
                if (button != null && button.isEnabled && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
                if (attempt % 8 == 7) find(root) { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                delay(100)
            }
            error("Cannot click $label")
        }
        try {
            waitFor("component check", 90_000) { !host.components.checking }
            val fake = SharedEngines(ModelOffer("Fixture ASR", "Fixture MT"),
                Recognizer { segment ->
                    check(segment.pcm.contentEquals(loadOfflineBenchmarkAudio(app)))
                    TranslationLine("en", OFFLINE_BENCHMARK_REFERENCE)
                }, Translator { source, target ->
                    check(source.text == OFFLINE_BENCHMARK_REFERENCE && target == "zh")
                    "请在蓝色传送门旁等我。"
                })
            ui { primary.tools.ui.page = if (real) Page.SETTINGS else Page.CAPTIONS }
            click(R.string.sharing_title)
            if (guestScreen) {
                waitFor("automatic discovery") { client.discovery.running }
                ui {
                    if (real) check(host.shareModels(checkNotNull(host.shareable))) else {
                        check(!guest.dictationReady && !guest.translationModelReady)
                        server.host(fake)
                    }
                }
            } else {
                click(R.string.sharing_host)
                click(R.string.sharing_start)
                waitFor("start from settings") { server.hosting != null }
            }
            ui {
                check(host.ongoing && !host.routes.editable)
                check(server.hosting?.speech?.isNotEmpty() == true && server.hosting?.text?.isNotEmpty() == true)
            }
            waitFor("server bind") { server.address.isNotEmpty() }
            waitFor("service registration") { server.advertised != null }
            val address = ui { server.address }
            results.putBoolean("registered", ui { !server.advertised.isNullOrEmpty() })
            if (!real) {
                val device = withTimeoutOrNull(8_000) {
                    while (ui { client.discovery.devices.none { it.address == address } }) delay(80)
                    ui { client.discovery.devices.first { it.address == address } }
                }
                results.putBoolean("discovered", device != null)
                ui { if (device != null) client.join(device) else client.joinManual(address) }
                waitFor("confirm rejection") { client.pending != null && server.pending != null }
                ui {
                    check(client.pending!!.digits == server.pending!!.digits)
                    // One-sided cancellation also removes the other device's pending dialog.
                    server.pending!!.decide(false)
                }
                waitFor("rejected connection", 4_000) { !client.active && server.pending == null && client.pending == null }
                ui { check(!guest.routes.shared && server.connections == 0 && server.hosting != null) }
            }
            ui { client.joinManual(address) }
            waitFor("pairing") { client.pending != null && server.pending != null }
            ui {
                val a = checkNotNull(server.pending)
                val b = checkNotNull(client.pending)
                check(a.address == address.substringBefore(':') && b.address == a.address)
                check(a.digits.length == 6 && a.digits == b.digits && a.hosting && !b.hosting)
                check(client.client == null && server.connections == 0)
                if (guestScreen) a.decide(true) else b.decide(true)
            }
            click(R.string.sharing_confirm)
            waitFor("connected") { client.client != null && server.connections == 1 }
            if (guestScreen) {
                click(R.string.sharing_apply)
                waitFor("model selection") { guest.routes.peer(true) != null && guest.routes.peer(false) != null }
            }
            val remote = ui {
                val remote = checkNotNull(client.client)
                check(remote.peer.offer == server.hosting)
                check(!guest.useSharedModels(ModelPeer(remote.peer.offer, address), true, true))
                if (!guestScreen) {
                    check(guest.useSharedModels(remote.peer, true, false))
                    check(guest.dictationReady && guest.routes.local(false))
                    check(guest.useSharedModels(remote.peer, true, true))
                }
                check(guest.speechReady && guest.captionPack().isEmpty() && !guest.routes.online)
                val state = guest.webRequest(JSONObject().put("action", "state"))
                check(address !in state.toString())
                if (!real) check(remote.peer.offer.speech !in state.toString())
                val offline = state.getJSONObject("offline")
                check(offline.getBoolean("asrLan") && offline.getBoolean("mtLan"))
                check(guest.webRequest(JSONObject().put("action", "configureTranslation")).has("error"))
                remote
            }
            if (!real) {
                // A second independent guest can use the same host, then leave on its own.
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                val other = ModelSharing(app, scope, { guest.lanGranted }, {}, {})
                try {
                    ui { other.joinManual(address) }
                    waitFor("second guest") { other.pending != null && server.pending != null }
                    ui {
                        val request = checkNotNull(server.pending)
                        val reply = checkNotNull(other.pending)
                        check(request.address == address.substringBefore(':') && request.digits == reply.digits)
                        request.decide(true)
                        reply.decide(true)
                    }
                    waitFor("two guests") { other.client != null && server.connections == 2 }
                    val extra = ui { checkNotNull(other.client) }
                    coroutineScope {
                        launch { AcceleratorCheck.speech(app, remote) }
                        launch { AcceleratorCheck.text(extra) }
                    }
                    results.putBoolean("twoGuests", true)
                } finally {
                    ui { other.stop() }
                    scope.cancel()
                }
                waitFor("one guest left") { server.connections == 1 && guest.speechReady }
            }
            if (!guestScreen) {
                ui { primary.finish() }
                waitFor("background host") { host.screen == null && host.ongoing }
            }
            waitFor("foreground notification") {
                app.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == 41 }
            }
            val start = android.os.SystemClock.elapsedRealtime()
            AcceleratorCheck.speech(app, remote)
            AcceleratorCheck.text(remote)
            results.putLong("inferenceMs", android.os.SystemClock.elapsedRealtime() - start)
            if (captions) {
                val source = VoiceDeviceCheck.FixtureSource(loadOfflineBenchmarkAudio(app))
                DatagramSocket(0, InetAddress.getByName(LOCAL_OSC_HOST)).use { receiver ->
                    ui {
                        val target = OscTarget(LOCAL_OSC_HOST, receiver.localPort)
                        check(guest.setTarget(target))
                        guest.ui.page = Page.CAPTIONS
                        val options = TranslationOptions(listOf("zh"))
                        check(guest.setCaptionOptions(options))
                        guest.startVoice(target, options, source)
                    }
                    waitFor("synthetic capture") { guest.voice?.captureReady == true }
                    ui { primary.finish() }
                    waitFor("background captions") { guest.screen == null && guest.voice?.captureReady == true }
                    source.play()
                    val line = checkNotNull(receiver.caption(18_000)) { guest.voiceNotice }
                    check("蓝" in line && "等" in line)
                    results.putBoolean("backgroundCaption", true)
                }
            } else delay(16_000) // keep the session open for one round of heartbeats
            ui { check(guest.speechReady); server.stop() }
            waitFor("disconnect") { !client.active && guest.voice == null }
            ui {
                check(guest.routes.shared && !guest.dictationReady && !guest.translationModelReady)
                check(guest.captionPack().isEmpty() && !guest.useSharedModels(remote.peer, true, true))
                guest.routes.clear()
                check(!guest.routes.external)
            }
        } finally {
            ui {
                secondary.close()
                primary.tools.stopAll()
                if (!primary.isFinishing) primary.finish()
            }
            app.deleteSharedPreferences(guestName)
        }
        Unit
    }
}
