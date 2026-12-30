package io.pocketosc

import android.app.NotificationManager
import android.os.Bundle
import android.os.SystemClock
import io.pocketosc.VoiceDeviceCheck.caption
import io.pocketosc.extensions.*
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.translation.TranslationOptions
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Two isolated devices on a trusted Wi-Fi network. The runner passes only the host's
 * installation UUID. The guest must discover the service and its endpoint on its own. */
internal object ExtensionLanChecks {
    fun run(activity: MainActivity, provider: String, instance: String, isHost: Boolean, results: Bundle) {
        require(activity.packageName == "io.pocketosc.check" && provider in setOf("vosk", "wetype"))
        val id = "io.pocketosc.extension.$provider"
        runBlocking(Dispatchers.Main) {
            withTimeout(150_000) {
                if (isHost) host(activity, id, results)
                else guest(activity, provider, "lan:$id@${UUID.fromString(instance)}", results)
            }
        }
    }

    private suspend fun await(step: String, timeout: Long = 15_000, ready: () -> Boolean) {
        check(withTimeoutOrNull(timeout) {
            while (!ready()) delay(50)
            true
        } == true) { "Timed out waiting for $step" }
    }

    private suspend fun host(activity: MainActivity, id: String, results: Bundle) {
        val session = activity.tools
        val packages = session.extensionPackages
        val sharing = session.extensionSharing
        val record = checkNotNull(session.extensions.find(id))
        val instance = checkNotNull(packages.state(id)).installed.instance
        val ready = activity.cacheDir.resolve("lan-ready")
        val stop = activity.cacheDir.resolve("lan-stop")
        val notifications = activity.getSystemService(NotificationManager::class.java)
        ready.delete()
        stop.delete()
        try {
            sharing.start(packages, record)
            check(sharing.hosting == id)
            packages.prepareSpeech(id)?.join()
            check(packages.preparationFailed == null)
            await("advertisement and notification") {
                sharing.address.isNotBlank() && notifications.activeNotifications.any { it.id == 41 }
            }
            activity.finish()
            await("background host") { session.screen == null && session.ongoing && sharing.active }
            ready.writeText(instance.toString())
            await("guest caption", 120_000) {
                check(session.ongoing && sharing.active)
                stop.exists()
            }
            results.putBoolean("backgroundHost", true)
        } finally {
            ready.delete()
            stop.delete()
            sharing.stop()
        }
        await("host stopped") { !session.ongoing && notifications.activeNotifications.none { it.id == 41 } }
    }

    private suspend fun guest(activity: MainActivity, provider: String, route: String, results: Bundle) {
        val session = activity.tools
        val packages = session.extensionPackages
        val discovery = session.lanExtensionDiscovery
        val completed = activity.cacheDir.resolve("lan-caption")
        completed.delete()
        check(session.extensions.packages.isEmpty() && !session.dictationReady)
        val sample = ProviderChecks.sample(activity, provider)
        try {
            val started = SystemClock.elapsedRealtime()
            session.extensionHost.browse(true)
            await("matching LAN service", 30_000) { discovery.devices.any { it.routeId == route } }
            results.putLong("discoveryMs", SystemClock.elapsedRealtime() - started)
            check(discovery.devices.single { it.routeId == route }.manifest.languages == listOf(sample.language))
            check(session.selectExtension(ExtensionTask.SPEECH, route))
            session.extensionHost.browse(false)
            check(discovery.running && session.dictationReady)
            val client = session.extensionHost.engine(route, ExtensionTask.SPEECH)
            client.open(RecognitionRequest()).cancel()
            withTimeout(25_000) { ProviderChecks.recognize(client, sample, results) }

            // Only a local text dictionary is installed. English uses the fixture translation.
            // Mandarin keeps the original via the same-language path.
            packages.importPackage { ExtensionPackageChecks.dictionary().inputStream() }.join()
            check(session.selectExtension(ExtensionTask.TRANSLATION, "org.example.fixture") && session.speechReady)
            val source = VoiceDeviceCheck.FixtureSource(sample.pcm)
            DatagramSocket(0, InetAddress.getByName(LOCAL_OSC_HOST)).use { receiver ->
                val target = OscTarget(LOCAL_OSC_HOST, receiver.localPort)
                check(session.setTarget(target))
                session.ui.page = Page.CAPTIONS
                val options = TranslationOptions(listOf("zh"), showOriginal = true)
                check(session.setCaptionOptions(options))
                session.startVoice(target, options, source)
                await("synthetic capture") { session.voice?.captureReady == true }
                activity.finish()
                await("background guest") { session.screen == null && session.voice?.captureReady == true }
                source.play()
                val line = checkNotNull(withContext(Dispatchers.IO) { receiver.caption(18_000) }) { session.voiceNotice }
                check(sample.words.all { it in line }) { "Unexpected OSC caption: $line" }
                if (provider == "vosk") check("请在蓝色传送门旁等我。" in line)
                results.putBoolean("backgroundCaption", true)
                check(withContext(Dispatchers.IO) { receiver.caption(2_500) } == null) { "Duplicate caption" }
            }
            check(session.voice?.captureReady == true && session.dictationReady)
            val pending = client.open(RecognitionRequest())
            try {
                pending.pushAudio(AudioFrame(ByteArray(640)))
                check(completed.createNewFile())
                check(withTimeout(15_000) { pending.events.first() } is RecognitionEvent.Error)
            } finally { pending.cancel() }
            results.putBoolean("streamDisconnected", true)
            await("provider loss", 25_000) { !session.dictationReady }
            await("capture shutdown", 5_000) { session.voice == null && source.closes.get() == 1 }
            check(!discovery.running) { "Discovery still active after background capture ended" }
            check(session.extensionRoutes.speech.extensionId == route && !session.routes.cloud(true))
            results.putBoolean("stoppedWithoutFallback", true)
        } finally {
            withContext(NonCancellable) {
                completed.delete()
                session.stopVoice()
                session.extensionHost.browse(false)
                session.extensionRoutes.clearAll()
                session.extensions.find("org.example.fixture")?.let { packages.remove(it).join() }
                sample.pcm.fill(0)
            }
        }
    }
}
