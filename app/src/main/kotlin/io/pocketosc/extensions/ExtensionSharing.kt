package io.pocketosc.extensions

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.*
import io.pocketosc.extension.lan.SpeechServer
import io.pocketosc.network.LanAdvertisement
import io.pocketosc.network.lanLinks
import io.pocketosc.network.watchLan
import kotlinx.coroutines.*

/** User-started, foreground-service backed LAN sharing of a single installed offline language. */
internal class ExtensionSharing(
    private val context: Context,
    private val scope: CoroutineScope,
    private val allowed: () -> Boolean,
    private val changed: () -> Unit,
) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var session: Job? = null
    internal val sessionId: Any? get() = session
    private var advertisement: LanAdvertisement? = null
    private var watch: AutoCloseable? = null
    var hosting by mutableStateOf<String?>(null)
        private set
    var failed by mutableStateOf<String?>(null)
        private set
    var address by mutableStateOf("")
        private set
    val active get() = hosting != null

    fun start(packages: ExtensionInstallations, record: ExtensionRecord) {
        if (active || packages.busy || ExtensionRuntime.LAN !in record.manifest.runtimes) return
        val state = packages.state(record.routeId) ?: return
        val language = state.selected?.language ?: return
        val client = packages.serviceClient(record) ?: return
        val link = manager.lanLinks().firstOrNull()
        if (!allowed() || manager == null || link == null) {
            failed = record.routeId
            return
        }
        val manifest = record.manifest.copy(languages = listOf(language))
        val relay = ExtensionSpeechRelay(client, language)
        val owner = scope.launch(start = CoroutineStart.LAZY) {
            val ticket = coroutineContext.job
            fun fail() {
                if (session === ticket) stop(lost = true)
            }
            try {
                watch = manager.watchLan(link, ::fail)
                val registered = CompletableDeferred<String>()
                SpeechServer(manifest.id, relay, link.address, link.prefix).use { server ->
                    withContext(Dispatchers.IO) { server.start { scope.launch { fail() } } }
                    ensureActive()
                    val info = LanExtensionAnnouncement.serviceInfo(manifest, server.port, link.network, state.installed.instance)
                    advertisement = LanAdvertisement(context) { registered.complete(it) }.also { it.register(info) }
                    val name = withTimeoutOrNull(12_000) { registered.await() }
                    check(!name.isNullOrEmpty() && allowed())
                    address = "${link.address.hostAddress}:${server.port}"
                    awaitCancellation()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                fail()
            }
        }
        failed = null
        hosting = record.routeId
        session = owner
        changed()
        packages.prepareSpeech(record.routeId)
        owner.start()
    }

    fun stop(lost: Boolean = false) {
        if (!active) return
        failed = hosting.takeIf { lost }
        hosting = null
        address = ""
        session?.cancel()
        session = null
        watch?.close()
        watch = null
        advertisement?.stop()
        advertisement = null
        changed()
    }
}
