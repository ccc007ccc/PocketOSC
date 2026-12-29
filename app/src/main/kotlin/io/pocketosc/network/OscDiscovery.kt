package io.pocketosc.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import java.net.Inet4Address
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Discover local VRChat services and settle the candidate list before changing the default. */
internal class OscDiscovery(context: Context, scope: CoroutineScope, changed: () -> Unit) :
    LanDiscovery<OscService, OscDevice>(context, scope, OscService.entries.associateWith { it.type }, changed) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override fun accept(type: OscService, name: String) = isVrChatService(name)

    override suspend fun resolve(type: OscService, name: String, network: Network?, address: Inet4Address,
                                 port: Int, attributes: Map<String, ByteArray?>): OscDevice? {
        val query = type == OscService.QUERY
        val udp = if (!query) port else withContext(Dispatchers.IO) {
            oscQueryPort(address, port) { socket -> connectivity.bindLan(network, address) { it.bindSocket(socket) } }
        } ?: return null
        return OscDevice(name, OscTarget(address.hostAddress!!, udp), type, network, if (query) port else null)
    }

    // Merge by the advertised endpoint first, before mapping the local game to loopback.
    override fun merge(devices: List<OscDevice>) = oscDevices(devices).map { it.routeLocal(connectivity::ownsAddress) }
}
