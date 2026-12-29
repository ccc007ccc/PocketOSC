package io.pocketosc.sharing

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.pocketosc.network.LanDiscovery
import io.pocketosc.network.LanLink
import io.pocketosc.network.lanLinks
import io.pocketosc.network.selectLink
import java.net.Inet4Address
import java.net.InetSocketAddress
import kotlinx.coroutines.CoroutineScope

private const val TYPE = "_pocketosc-ml._tcp."
private const val PREFIX = "PocketOSC-"

// A second app profile may be running on the same LAN interface. A single
// PocketSession never browses its own advertisement while it is hosting.
internal fun ConnectivityManager?.modelLink(address: Inet4Address, network: Network?) =
    lanLinks(network).singleOrNull { it.address == address } ?: selectLink(address, network)

internal data class ModelHost(val name: String, val endpoint: InetSocketAddress, val link: LanLink) {
    val address get() = endpoint.address.hostAddress.orEmpty() + ":" + endpoint.port
}

/** Discover addresses only. Do not connect to a network-supplied address until selected. */
internal class ModelDiscovery(context: Context, scope: CoroutineScope) :
    LanDiscovery<Unit, ModelHost>(context, scope, mapOf(Unit to TYPE)) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    override fun accept(type: Unit, name: String) = name.startsWith(PREFIX) && name.length <= 63 &&
        name.all { it in ' '..'~' }

    override suspend fun resolve(type: Unit, name: String, network: Network?, address: Inet4Address, port: Int) =
        manager.modelLink(address, network)?.let { ModelHost(name, InetSocketAddress(address, port), it) }

    override fun merge(devices: List<ModelHost>) = devices.distinctBy { it.endpoint }.sortedBy { it.name }
}

/** Keep the manual address usable even if the router filters multicast. */
internal class ModelAdvertisement(context: Context, private val onResult: (String) -> Unit) :
    NsdManager.RegistrationListener {
    private val manager = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var stopped = false

    fun register(link: LanLink, port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = PREFIX + port
            serviceType = TYPE
            this.port = port
            if (Build.VERSION.SDK_INT >= 33) network = link.network
        }
        try { checkNotNull(manager).registerService(info, NsdManager.PROTOCOL_DNS_SD, this) }
        catch (_: RuntimeException) { onResult("") }
    }

    fun stop() {
        stopped = true
        try { manager?.unregisterService(this) } catch (_: RuntimeException) { }
    }

    override fun onServiceRegistered(info: NsdServiceInfo) {
        main.post { if (stopped) stop() else onResult(info.serviceName) }
    }
    override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
        main.post { if (!stopped) onResult("") }
    }
    override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
    override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
}
