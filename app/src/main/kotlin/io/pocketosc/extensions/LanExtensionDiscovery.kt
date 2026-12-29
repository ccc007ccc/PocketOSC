package io.pocketosc.extensions

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import io.pocketosc.network.LanDiscovery
import io.pocketosc.network.lanLinks
import io.pocketosc.network.selectLink
import java.net.Inet4Address
import java.net.InetSocketAddress
import kotlinx.coroutines.CoroutineScope

private const val EXTENSION_SERVICE_TYPE = "_pocketosc-ext._tcp."
private const val EXTENSION_SERVICE_PREFIX = "PocketOSC-EXT-"

internal data class LanExtensionHost(
    val routeId: String,
    val manifest: ExtensionManifest,
    val endpoint: InetSocketAddress,
    val network: Network?,
    val displayName: String,
)

/** A stable per-installation ID follows an explicitly selected provider across DHCP or port changes.
 * Legacy providers have no device field and retain their original address-based route. */
internal fun lanExtensionRoute(id: String, host: String, port: Int, attributes: Map<String, ByteArray?>): String? {
    if ("device" !in attributes) return "lan:$id@$host:$port"
    val bytes = attributes["device"] ?: return null
    if (bytes.size != 36) return null
    val instance = bytes.decodeToString()
    return if (LAN_INSTANCE.matches(instance)) "lan:$id@$instance" else null
}

private val LAN_INSTANCE = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

/** Discovers extension providers without mixing them into official model discovery. */
internal class LanExtensionDiscovery(
    context: Context,
    scope: CoroutineScope,
    changed: () -> Unit,
) : LanDiscovery<Unit, LanExtensionHost>(context, scope, mapOf(Unit to EXTENSION_SERVICE_TYPE), changed) {
    private val connectivity by lazy(LazyThreadSafetyMode.NONE) {
        context.getSystemService(ConnectivityManager::class.java)
    }
    private val wifi by lazy(LazyThreadSafetyMode.NONE) {
        context.applicationContext.getSystemService(WifiManager::class.java)
    }
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun start() {
        if (Build.VERSION.SDK_INT <= 32 && multicastLock == null) {
            multicastLock = runCatching {
                wifi?.createMulticastLock("PocketOSC-extension-discovery")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }
        super.start()
        if (!running) releaseMulticastLock()
    }

    override fun stop() {
        try { super.stop() } finally { releaseMulticastLock() }
    }

    private fun releaseMulticastLock() {
        val lock = multicastLock ?: return
        multicastLock = null
        runCatching { if (lock.isHeld) lock.release() }
    }

    override fun accept(type: Unit, name: String) = name.startsWith(EXTENSION_SERVICE_PREFIX) &&
        name.length <= 63 && name.all { it in ' '..'~' }

    override suspend fun resolve(
        type: Unit,
        name: String,
        network: Network?,
        address: Inet4Address,
        port: Int,
        attributes: Map<String, ByteArray?>,
    ): LanExtensionHost? {
        if (port !in 1..65535) return null
        val manifest = LanExtensionAdvertisement.parse(attributes) ?: return null
        val displayName = manifest.name
        val link = connectivity.lanLinks(network).singleOrNull { it.address == address }
            ?: connectivity.selectLink(address, network) ?: return null
        val host = address.hostAddress ?: return null
        val routeId = lanExtensionRoute(manifest.id, host, port, attributes) ?: return null
        return LanExtensionHost(routeId, manifest, InetSocketAddress(address, port), link.network, displayName)
    }

    override fun merge(devices: List<LanExtensionHost>) = devices.groupBy { it.routeId }
        .values.mapNotNull { candidates -> candidates.distinct().singleOrNull() }.sortedBy { it.displayName }
}
