package io.pocketosc.sharing

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.network.*
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Semaphore
import kotlinx.coroutines.*

internal enum class ShareProblem { NETWORK, CONNECT, LOST }

/** Commands and state live on main. Joining is exclusive with hosting, and neither
 * mode survives process death. Each listener is tied to one physical LAN address. */
internal class ModelSharing(
    private val app: Context, private val scope: CoroutineScope,
    private val allowed: () -> Boolean, private val changed: () -> Unit,
    private val disconnected: (ModelPeer) -> Unit, private val profile: String,
) {
    val discovery = ModelDiscovery(app, scope)
    private val manager = app.getSystemService(ConnectivityManager::class.java)
    private var callback: AutoCloseable? = null
    private var advertisement: LanAdvertisement? = null
    private var session: Job? = null
    internal val sessionId: Any? get() = session
    var hosting by mutableStateOf<ModelOffer?>(null)
        private set
    var client by mutableStateOf<ModelClient?>(null)
        private set
    var joining by mutableStateOf(false)
        private set
    var address by mutableStateOf("")
        private set
    var advertised by mutableStateOf<String?>(null)
        private set
    var connections by mutableIntStateOf(0)
        private set
    var problem by mutableStateOf<ShareProblem?>(null)
        private set
    val active get() = hosting != null || joining || client != null

    private var screenBrowsing = false
    private var webBrowsing = false

    fun browse(enabled: Boolean, web: Boolean = false) {
        if (web) webBrowsing = enabled else screenBrowsing = enabled
        if (!active && allowed() && (webBrowsing || screenBrowsing)) discovery.start() else discovery.stop()
    }

    fun host(engines: SharedEngines) {
        if (active || !allowed()) return
        val link = manager.lanLinks().firstOrNull() ?: return fail(ShareProblem.NETWORK)
        hosting = engines.offer
        start(link) { owner ->
            val server = ServerSocket()
            server.whileOpen {
                server.bind(InetSocketAddress(link.address, 0), 6)
                val identity = ModelTls.identity(profile)
                withContext(Dispatchers.Main.immediate) {
                    check(session === owner)
                    address = link.address.hostAddress.orEmpty() + ":" + server.localPort
                    advertisement = LanAdvertisement(app) { advertised = it }.also {
                        it.register(modelServiceInfo(link, server.localPort, identity.fingerprint))
                    }
                }
                // Count handshakes and active clients against the same limit.
                val slots = Semaphore(4)
                while (isActive) {
                    val raw = server.accept()
                    val peer = raw.inetAddress as? Inet4Address
                    if (peer == null || !peer.isSiteLocalAddress || !sameSubnet(link.address, peer, link.prefix) ||
                        !slots.tryAcquire()) {
                        raw.close()
                        continue
                    }
                    launch {
                        try {
                            raw.use { accept(owner, raw, engines, identity) }
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { /* Only this peer leaves the session. */ }
                    }.invokeOnCompletion { runCatching { raw.close() }; slots.release() }
                }
            }
        }
    }

    private suspend fun accept(owner: Job, raw: Socket, engines: SharedEngines, identity: ModelTls.Identity) {
        raw.whileOpen {
            val tls = ModelTls.open(raw, identity, hosting = true)
            tls.use {
                withContext(Dispatchers.Main.immediate) {
                    check(session === owner && allowed())
                    connections++
                }
                try {
                    ModelTls.offer(tls, engines.offer)
                    ModelChannel(tls).serve(engines)
                } finally {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        if (session === owner) connections--
                    }
                }
            }
        }
    }

    fun join(device: ModelHost) {
        if (device !in discovery.devices) return fail(ShareProblem.NETWORK)
        join(device.endpoint, device)
    }

    fun joinManual(value: String) {
        val endpoint = pastedEndpoint(value.trim()) ?: return fail(ShareProblem.NETWORK)
        join(endpoint, discovery.devices.firstOrNull { it.endpoint == endpoint })
    }

    private fun join(endpoint: InetSocketAddress, discovered: ModelHost?) {
        if (active || !allowed()) return
        val peer = endpoint.address as? Inet4Address ?: return fail(ShareProblem.NETWORK)
        val expected = discovered?.link
        val link = manager.modelLink(peer, expected?.network) ?: return fail(ShareProblem.NETWORK)
        if (expected != null && link != expected) return fail(ShareProblem.NETWORK)
        joining = true
        address = peer.hostAddress.orEmpty() + ":" + endpoint.port
        start(link) { owner ->
            val raw = Socket()
            raw.whileOpen {
                // Android routes an address owned by this interface internally. A VPN may
                // forbid explicit physical-network binding even for that same-device path.
                if (link.address != peer) manager.bindLan(link.network, peer, link) { it.bindSocket(raw) }
                raw.connect(endpoint, 5_000)
                val tls = ModelTls.open(raw, ModelTls.identity(profile), hosting = false,
                    expectedFingerprint = discovered?.fingerprint)
                tls.use {
                    val offer = ModelTls.offered(tls)
                    val active = withContext(Dispatchers.Main.immediate) {
                        check(session === owner && allowed())
                        val next = ModelClient(ModelPeer(offer, address), ModelChannel(tls))
                        client = next
                        joining = false
                        next
                    }
                    active.listen()
                }
            }
        }
    }

    private fun fail(cause: ShareProblem) { problem = cause }

    private fun start(link: LanLink, run: suspend (Job) -> Unit) {
        webBrowsing = false
        discovery.stop()
        problem = null
        val owner = scope.launch(start = CoroutineStart.LAZY) {
            val ticket = coroutineContext.job
            try {
                callback = checkNotNull(manager).watchLan(link) { if (session === ticket) stop(ShareProblem.LOST) }
                run(ticket)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                if (session === ticket) stop(if (joining) ShareProblem.CONNECT else ShareProblem.LOST)
            } finally {
                if (session === ticket) stop(ShareProblem.LOST)
            }
        }
        session = owner
        changed()
        owner.start()
    }

    fun stop(reason: ShareProblem? = null) {
        val previous = client
        val job = session
        session = null
        webBrowsing = false
        discovery.stop()
        advertisement?.stop()
        advertisement = null
        callback?.close()
        callback = null
        job?.cancel()
        hosting = null
        joining = false
        client = null
        connections = 0
        address = ""
        advertised = null
        problem = reason
        if (previous != null) disconnected(previous.peer)
        if (job != null) changed()
    }
}
