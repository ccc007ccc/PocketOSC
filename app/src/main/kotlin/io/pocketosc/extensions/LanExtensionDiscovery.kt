package io.pocketosc.extensions

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import io.pocketosc.network.LanDiscovery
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
        val link = connectivity.selectLink(address, network) ?: return null
        val host = address.hostAddress ?: return null
        val routeId = "lan:${manifest.id}@$host:$port"
        return LanExtensionHost(routeId, manifest, InetSocketAddress(address, port), link.network, displayName)
    }

    override fun merge(devices: List<LanExtensionHost>) = devices.distinctBy { it.routeId }.sortedBy { it.displayName }
}
