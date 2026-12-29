package io.pocketosc.sharing

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Handler
import android.os.Looper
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

internal class PairCheck(val address: String, val digits: String, val hosting: Boolean) {
    private val answer = CompletableDeferred<Boolean>()
    fun decide(allow: Boolean) { answer.complete(allow) }
    suspend fun await() = answer.await()
}

internal enum class ShareProblem { NETWORK, CONNECT, LOST }

/** Commands and state live on main. Joining is exclusive with hosting, and neither
 * mode survives process death. Each listener is tied to one physical LAN address. */
internal class ModelSharing(
    private val app: Context, private val scope: CoroutineScope,
    private val allowed: () -> Boolean, private val changed: () -> Unit,
    private val disconnected: (ModelPeer) -> Unit,
) {
    val discovery = ModelDiscovery(app, scope)
    private val manager = app.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var advertisement: ModelAdvertisement? = null
    private var session: Job? = null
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
    var pending by mutableStateOf<PairCheck?>(null)
        private set
    var problem by mutableStateOf<ShareProblem?>(null)
        private set
    val active get() = hosting != null || joining || client != null

    fun host(engines: SharedEngines) {
        if (active || !allowed()) return
        val link = manager.lanLinks().firstOrNull() ?: return fail(ShareProblem.NETWORK)
        hosting = engines.offer
        start(link) { owner ->
            val server = ServerSocket()
            server.whileOpen {
                server.bind(InetSocketAddress(link.address, 0), 6)
                val identity = ModelTls.host()
                withContext(Dispatchers.Main.immediate) {
                    check(session === owner)
                    address = link.address.hostAddress.orEmpty() + ":" + server.localPort
                    advertisement = ModelAdvertisement(app) { advertised = it }.also { it.register(link, server.localPort) }
                }
                // Bound concurrent handshakes as well as approved clients.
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

    private suspend fun accept(owner: Job, raw: Socket, engines: SharedEngines, identity: ModelTls.Host) {
        raw.whileOpen {
            val tls = ModelTls.open(raw, identity) { confirm(owner, raw, it) }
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
        join(device.endpoint, device.link)
    }

    fun joinManual(value: String) {
        val endpoint = pastedEndpoint(value.trim()) ?: return fail(ShareProblem.NETWORK)
        join(endpoint, null)
    }

    private fun join(endpoint: InetSocketAddress, expected: LanLink?) {
        if (active || !allowed()) return
        val peer = endpoint.address as? Inet4Address ?: return fail(ShareProblem.NETWORK)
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
                val tls = ModelTls.open(raw, null) { confirm(owner, raw, it) }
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

    private suspend fun confirm(owner: Job, raw: Socket, code: String) = withContext(Dispatchers.Main.immediate) {
        if (session !== owner || pending != null || !allowed()) return@withContext false
        val check = PairCheck(raw.inetAddress.hostAddress.orEmpty(), code, hosting != null)
        pending = check
        try { check.await() && session === owner }
        finally { if (pending === check) pending = null }
    }

    private fun start(link: LanLink, run: suspend (Job) -> Unit) {
        discovery.stop()
        problem = null
        val owner = scope.launch(start = CoroutineStart.LAZY) {
            val ticket = coroutineContext.job
            try {
                watch(ticket, link)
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

    private fun watch(owner: Job, link: LanLink) {
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (session === owner && network == link.network) stop(ShareProblem.LOST)
            }
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                if (session === owner && network == link.network && link !in manager.lanLinks(network))
                    stop(ShareProblem.LOST)
            }
        }
        callback = listener
        checkNotNull(manager).registerNetworkCallback(lanRequest(), listener, Handler(Looper.getMainLooper()))
        check(link in manager.lanLinks(link.network))
    }

    fun stop(reason: ShareProblem? = null) {
        val previous = client
        val job = session
        session = null
        discovery.stop()
        advertisement?.stop()
        advertisement = null
        callback?.let { try { manager?.unregisterNetworkCallback(it) } catch (_: RuntimeException) { } }
        callback = null
        pending?.decide(false)
        pending = null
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
