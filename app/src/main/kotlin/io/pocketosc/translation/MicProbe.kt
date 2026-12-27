package io.pocketosc.translation

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.network.OscDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address

internal data class ProbeReading(val event: MicSignal, val ms: Long)
internal data class ProbePorts(val address: String, val udp: Int, val tcp: Int)

/** Receives OSC microphone status. The diagnostic path never opens the microphone. */
internal class MicProbe(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val registrations = mutableListOf<NsdManager.RegistrationListener>()
    private var receiver: MicOscReceiver? = null
    private var source: OscDevice? = null
    private var query: Job? = null
    private var queryScope: CoroutineScope? = null
    private var selectedPeer: Inet4Address? = null
    private var targetPort: Int? = null
    private var queryTimeout: Runnable? = null
    val receivedGameStatus get() = statusOrder?.hasStatus() == true
    @Volatile private var statusQuery: LiveQuery? = null
    private var statusOrder: MicStatusOrder? = null

    private data class LiveQuery(val peer: Inet4Address, val port: Int, val network: Network?, val order: MicStatusOrder) {
        @Synchronized fun read(): Boolean {
            val revision = order.beginQuery()
            val observedMs = System.nanoTime() / 1_000_000L
            val status = queryMicStatus(network, peer, port)
            val applied = order.completeQuery(revision, status, System.nanoTime() / 1_000_000L, observedMs)
            // A fresh UDP event is never overridden by an older query. A query-capable
            // session still has to read a fresh value before actually sending.
            return applied || (status == null && order.eventsOnly())
        }
    }
    private var generation = 0
    private val batchLock = Any()
    private val batch = ArrayList<ProbeReading>()
    private var pending = false
    private var overflow = false
    private var activeTicket = 0
    private var onFailure: ((String) -> Unit)? = null
    var ports by mutableStateOf<ProbePorts?>(null)
        private set
    var lastSignal by mutableStateOf<MicSignal?>(null)
        private set
    var readings by mutableStateOf(emptyList<ProbeReading>())
        private set
    var info by mutableStateOf("")
        private set
    var statusSource by mutableStateOf(MicStatusSource.WAITING.title)
        private set
    val running get() = ports != null
    var network: Network? = null
        private set

    fun start(peer: Inet4Address, discovered: OscDevice? = null,
              onSignal: ((List<MicSignal>, Long) -> Unit)? = null, queryScope: CoroutineScope? = null,
              targetPort: Int? = null, onVerified: ((List<MicSignal>, Long) -> Unit)? = null,
              onFailure: ((String) -> Unit)? = null) {
        stop()
        source = discovered
        selectedPeer = peer
        this.targetPort = targetPort
        this.queryScope = queryScope
        this.onFailure = onFailure
        val started = System.nanoTime()
        val ticket = generation
        val order = onSignal?.let { notify ->
            MicStatusOrder(notify, onVerified ?: notify) { source ->
                main.post {
                    if (generation == ticket) {
                        statusSource = source.title
                        info = ""
                    }
                }
            }
        }
        statusOrder = order
        var window = started
        var signalCount = 0
        var limited = false
        try {
            val link = if (peer.isLoopbackAddress) null else selectLink(peer, discovered?.network)
            val address = link?.address ?: if (peer.isLoopbackAddress) peer else {
                fail("目标与手机不在同一可用的 Wi-Fi 或以太网子网。")
                return
            }
            network = link?.network
            synchronized(batchLock) { activeTicket = ticket }
            val opened = MicOscReceiver.open(address, peer, { events, time ->
                if (onSignal == null) receive(ticket, events, (time - started) / 1_000_000L)
                else if (!limited) {
                    if (time - window >= 1_000_000_000L) {
                        signalCount = 0
                        window = time
                    }
                    signalCount += events.size
                    if (signalCount <= 128) order?.receive(events, time / 1_000_000L)
                    else {
                        limited = true
                        // Invalidate before posting the failure so speech intake closes immediately.
                        order?.receive(listOf(MicSignal.AVATAR_CHANGED), time / 1_000_000L)
                        main.post { if (generation == ticket) fail("开麦回传过于频繁，已停止录音。") }
                    }
                }
            }, {
                order?.receive(listOf(MicSignal.AVATAR_CHANGED), System.nanoTime() / 1_000_000L)
                main.post { if (generation == ticket) fail("监听中断，请重新检查。") }
            })
            receiver = opened
            ports = ProbePorts(address.hostAddress.orEmpty(), opened.udpPort, opened.queryPort)
            info = "正在连接 VRChat 并读取麦克风状态…"
            if (order != null) {
                val waiting = Runnable {
                    if (ticket == generation && !order.hasStatus()) {
                        info = if (statusQuery == null)
                            "未发现麦克风状态。请在游戏中开启 OSC，确认手机和游戏在同一局域网，优先选择自动发现的 VRChat 设备。"
                        else "已找到游戏，但读不到麦克风状态。请确认 VRChat 已开启 OSC，且允许局域网通信。"
                    }
                }
                queryTimeout = waiting
                main.postDelayed(waiting, 4_000L)
            }
            startQuery(discovered)
            if (link != null) {
                watch(link, ticket)
                publish(link.network, "_oscjson._tcp.", opened.queryPort, ticket)
                publish(link.network, "_osc._udp.", opened.udpPort, ticket)
            } else if (order == null) info = "本机回环地址仅用于测试。"
        } catch (_: Exception) { fail("无法启动局域网监听，请检查权限和网络。") }
    }

    /** Recheck immediately before a packet. MUTED can finish its bounded pre-mute tail. */
    fun checkBeforeSend(): Boolean = statusQuery?.read() ?: true

    private fun startQuery(discovered: OscDevice?) {
        val port = discovered?.queryPort ?: return
        val order = statusOrder ?: return
        val peer = selectedPeer ?: return
        val scope = queryScope ?: return
        if (statusQuery != null) return
        val client = LiveQuery(peer, port, network, order)
        statusQuery = client
        query = scope.launch {
            while (isActive) {
                withContext(Dispatchers.IO) { client.read() }
                delay(500L)
            }
        }
    }

    fun checkSource(devices: List<OscDevice>) {
        if (!running) return
        val original = source
        if (original != null) {
            val current = devices.singleOrNull { it.name == original.name && it.target == original.target && it.network == original.network }
            if (current == null || original.queryPort != null && current.queryPort != original.queryPort) {
                fail("已选游戏设备已离线或地址已变化，请重新开启头顶字幕。")
                return
            }
            source = current
            startQuery(current)
        } else {
            val host = selectedPeer?.hostAddress ?: return
            val match = devices.singleOrNull { it.target.host == host && it.target.port == targetPort &&
                it.queryPort != null && (it.network == null || it.network == network) } ?: return
            source = match
            startQuery(match)
        }
    }

    fun stop() {
        generation++
        onFailure = null
        statusOrder?.close()
        statusOrder = null
        statusQuery = null
        selectedPeer = null
        targetPort = null
        queryScope = null
        query?.cancel()
        query = null
        queryTimeout?.let(main::removeCallbacks)
        queryTimeout = null
        synchronized(batchLock) {
            activeTicket = generation
            batch.clear()
            pending = false
            overflow = false
        }
        receiver?.close()
        receiver = null
        network = null
        source = null
        for (item in registrations) runCatching { nsd?.unregisterService(item) }
        registrations.clear()
        networkCallback?.let { runCatching { connectivity?.unregisterNetworkCallback(it) } }
        networkCallback = null
        ports = null
        lastSignal = null
        readings = emptyList()
        info = ""
        statusSource = MicStatusSource.WAITING.title
    }

    private fun fail(reason: String) {
        val failed = onFailure
        stop()
        info = reason
        failed?.invoke(reason)
    }

    private fun receive(ticket: Int, events: List<MicSignal>, ms: Long) {
        synchronized(batchLock) {
            if (ticket != activeTicket) return
            if (!overflow && batch.size + events.size <= 64) {
                events.forEach { batch.add(ProbeReading(it, ms)) }
            } else {
                batch.clear()
                overflow = true
            }
            if (pending) return
            pending = true
        }
        // Bound main-thread updates even when the peer sends repeated status packets.
        main.postDelayed({
            if (generation != ticket) return@postDelayed
            val (items, dropped) = synchronized(batchLock) {
                val result = batch.toList() to overflow
                batch.clear()
                pending = false
                overflow = false
                result
            }
            if (dropped) {
                lastSignal = null
                info = "回传过多，已丢弃，请重新切换游戏麦克风。"
            } else {
                lastSignal = items.lastOrNull()?.event ?: lastSignal
                readings = (readings + items).takeLast(12)
            }
        }, 40L)
    }

    private data class LanLink(val network: Network, val address: Inet4Address, val prefix: Int)

    @Suppress("DEPRECATION") // Local Wi-Fi can coexist with default mobile data.
    private fun selectLink(peer: Inet4Address, expected: Network?): LanLink? {
        if (!peer.isSiteLocalAddress) return null
        val manager = connectivity ?: return null
        val links = manager.allNetworks.filter { expected == null || it == expected }.flatMap { network ->
            val capabilities = manager.getNetworkCapabilities(network)
            if (capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
                !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) emptyList()
            else manager.getLinkProperties(network)?.linkAddresses.orEmpty().mapNotNull { link ->
                val local = link.address as? Inet4Address
                if (local != null && local.isSiteLocalAddress && local != peer && sameSubnet(local, peer, link.prefixLength))
                    LanLink(network, local, link.prefixLength) else null
            }
        }.distinct()
        val prefix = links.maxOfOrNull { it.prefix } ?: return null
        return links.singleOrNull { it.prefix == prefix }
    }

    private fun watch(link: LanLink, ticket: Int) {
        val manager = checkNotNull(connectivity)
        val watcher = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (network == link.network && ticket == generation) fail("局域网连接已断开，请重新检查。")
            }
            override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) {
                if (network == link.network && ticket == generation && props.linkAddresses.none {
                        it.address == link.address && it.prefixLength == link.prefix
                    }) fail("手机局域网地址已变化，请重新检查。")
            }
        }
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build()
        manager.registerNetworkCallback(request, watcher, main)
        networkCallback = watcher
        val current = manager.getLinkProperties(link.network) ?: error("LAN lost")
        check(current.linkAddresses.any { it.address == link.address && it.prefixLength == link.prefix })
    }

    private fun publish(network: Network, type: String, port: Int, ticket: Int) {
        val service = NsdServiceInfo().apply {
            serviceName = "PocketOSC Mic Check"
            serviceType = type
            this.port = port
            if (Build.VERSION.SDK_INT >= 33) this.network = network
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                main.post {
                    if (ticket == generation && type == "_oscjson._tcp.") {
                        if (statusOrder == null) this@MicProbe.info = "接收器已发布，等待游戏回传。"
                    }
                }
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                main.post {
                    if (ticket == generation) fail("无法发布 $type（错误 $errorCode），请检查局域网权限。")
                }
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        checkNotNull(nsd).registerService(service, NsdManager.PROTOCOL_DNS_SD, listener)
        registrations.add(listener)
    }
}

internal fun sameSubnet(a: Inet4Address, b: Inet4Address, prefix: Int): Boolean {
    val first = a.address
    val second = b.address
    if (prefix !in 1..32) return false
    for (i in first.indices) {
        val bits = (prefix - i * 8).coerceIn(0, 8)
        val mask = (0xff shl (8 - bits)) and 0xff
        if (((first[i].toInt() xor second[i].toInt()) and mask) != 0) return false
    }
    return true
}
