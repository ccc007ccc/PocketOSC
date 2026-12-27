package io.pocketosc.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import java.net.DatagramSocket
import java.net.Inet4Address

/** Pin captions to the selected LAN for the entire recording. No OSC receiver is needed. */
internal class CaptionRoute(context: Context, private val disconnected: (String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var source: OscDevice? = null
    private var generation = 0

    /** Returns a per-session binder. An old send can never bind to a later session's network. */
    fun open(peer: Inet4Address, discovered: OscDevice?): ((DatagramSocket) -> Unit)? {
        close()
        if (peer.isLoopbackAddress) return {}
        return try {
            val link = selectLink(peer, discovered?.network) ?: return null
            source = discovered
            watch(link, generation)
            link.network::bindSocket
        } catch (_: RuntimeException) {
            close()
            null
        }
    }

    fun checkSource(devices: List<OscDevice>) {
        val selected = source ?: return
        if (devices.none { it.name == selected.name && it.target == selected.target && it.network == selected.network })
            disconnected("已选游戏设备已离线或地址已变化，请重新开启头顶字幕。")
    }

    fun close() {
        generation++
        source = null
        networkCallback?.let { runCatching { connectivity?.unregisterNetworkCallback(it) } }
        networkCallback = null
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
                if (network == link.network && ticket == generation) disconnected("局域网连接已断开，请重新检查。")
            }
            override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) {
                if (network == link.network && ticket == generation && props.linkAddresses.none {
                        it.address == link.address && it.prefixLength == link.prefix
                    }) disconnected("手机局域网地址已变化，请重新检查。")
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
