package io.pocketfbt.translation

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
import io.pocketfbt.OscDevice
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
    val running get() = ports != null
    var network: Network? = null
        private set

    fun start(peer: Inet4Address, discovered: OscDevice? = null,
              onSignal: ((List<MicSignal>, Long) -> Unit)? = null, onFailure: ((String) -> Unit)? = null) {
        stop()
        source = discovered
        this.onFailure = onFailure
        val started = System.nanoTime()
        val ticket = generation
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
                    if (signalCount <= 128) onSignal(events, time / 1_000_000L)
                    else {
                        limited = true
                        // Invalidate before posting the failure so speech intake closes immediately.
                        onSignal(listOf(MicSignal.AVATAR_CHANGED), time / 1_000_000L)
                        main.post { if (generation == ticket) fail("开麦回传过于频繁，已停止录音。") }
                    }
                }
            }, {
                onSignal?.invoke(listOf(MicSignal.AVATAR_CHANGED), System.nanoTime() / 1_000_000L)
                main.post { if (generation == ticket) fail("监听中断，请重新检查。") }
            })
            receiver = opened
            ports = ProbePorts(address.hostAddress.orEmpty(), opened.udpPort, opened.queryPort)
            if (link == null) {
                info = "本机回环地址仅用于测试。"
                return
            }
            watch(link, ticket)
            publish(link.network, "_oscjson._tcp.", opened.queryPort, ticket)
            publish(link.network, "_osc._udp.", opened.udpPort, ticket)
            info = "正在发布接收器，等待游戏回传。"
        } catch (_: Exception) { fail("无法启动局域网监听，请检查权限和网络。") }
    }

    fun checkSource(devices: List<OscDevice>) {
        val original = source ?: return
        if (devices.none { it.name == original.name && it.target == original.target && it.network == original.network }) {
            fail("已选游戏设备已离线或地址已变化，请重新检查。")
        }
    }

    fun stop() {
        generation++
        onFailure = null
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
                        this@MicProbe.info = "接收器已发布。请在游戏中关麦、开麦、再关麦。"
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
