package io.pocketosc.network

import android.net.ConnectivityManager
import android.net.Network
import android.net.LinkProperties
import android.os.Handler
import android.os.Looper
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.system.ErrnoException
import android.system.OsConstants
import java.net.Inet4Address
import java.net.SocketException

internal fun lanRequest(): NetworkRequest = NetworkRequest.Builder()
    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
    .build()

@Suppress("DEPRECATION") // NSD on API 28–32 doesn't identify the network.
internal fun ConnectivityManager?.ownsAddress(address: Inet4Address, network: Network?): Boolean {
    val manager = this ?: return false
    return try {
        val networks = if (network != null) arrayOf(network) else manager.allNetworks
        networks.any { link -> manager.getLinkProperties(link)?.linkAddresses?.any { it.address == address } == true }
    } catch (_: SecurityException) { false }
}

internal data class LanLink(val network: Network, val address: Inet4Address, val prefix: Int)

@Suppress("DEPRECATION") // Local Wi-Fi can coexist with default mobile data.
internal fun ConnectivityManager?.lanLinks(expected: Network? = null): List<LanLink> {
    val manager = this ?: return emptyList()
    return try {
        manager.allNetworks.filter { expected == null || it == expected }.flatMap { network ->
            val capabilities = manager.getNetworkCapabilities(network)
            if (capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
                !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) emptyList()
            else manager.getLinkProperties(network)?.linkAddresses.orEmpty().mapNotNull { link ->
                val local = link.address as? Inet4Address
                if (local != null && local.isSiteLocalAddress && link.prefixLength in 1..32)
                    LanLink(network, local, link.prefixLength) else null
            }
        }.distinct()
    } catch (_: SecurityException) { emptyList() }
}

internal fun ConnectivityManager?.selectLink(peer: Inet4Address, expected: Network?): LanLink? {
    if (!peer.isSiteLocalAddress) return null
    val links = lanLinks(expected).filter { it.address != peer && sameSubnet(it.address, peer, it.prefix) }
    val prefix = links.maxOfOrNull { it.prefix } ?: return null
    return links.singleOrNull { it.prefix == prefix }
}

/** Try the network that published the service. If a VPN disallows explicit binding,
 * keep the system route only when that LAN still uniquely matches the peer. */
internal inline fun ConnectivityManager?.bindLan(network: Network?, peer: Inet4Address,
                                                  expected: LanLink? = null, bind: (Network) -> Unit) {
    if (network == null) return
    try {
        bind(network)
    } catch (failure: SocketException) {
        val errno = (failure.cause as? ErrnoException)?.errno
        if (errno != OsConstants.EPERM && errno != OsConstants.EACCES) throw failure
        val manager = this ?: throw failure
        val active = manager.getNetworkCapabilities(manager.activeNetwork)
        if (active?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) throw failure
        if (expected == null && manager.ownsAddress(peer, network)) return
        val current = manager.selectLink(peer, null) ?: throw failure
        if (current.network != network || expected != null && current != expected) throw failure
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

/** Tie a sharing session to its original local address, even when the default route changes. */
internal fun ConnectivityManager.watchLan(link: LanLink, lost: () -> Unit): AutoCloseable {
    val listener = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            if (network == link.network) lost()
        }
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            if (network == link.network && link !in lanLinks(network)) lost()
        }
    }
    registerNetworkCallback(lanRequest(), listener, Handler(Looper.getMainLooper()))
    val watch = AutoCloseable { runCatching { unregisterNetworkCallback(listener) } }
    if (link !in lanLinks(link.network)) {
        watch.close()
        error("LAN address changed")
    }
    return watch
}
