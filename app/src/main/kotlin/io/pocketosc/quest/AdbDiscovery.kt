package io.pocketosc.quest

import android.content.Context
import android.net.Network
import androidx.compose.runtime.snapshotFlow
import io.pocketosc.network.LanDiscovery
import java.net.Inet4Address
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal enum class AdbService(val type: String) {
    PAIR("_adb-tls-pairing._tcp."), TLS("_adb-tls-connect._tcp."), TCP("_adb._tcp.")
}

internal data class AdbDevice(
    val service: AdbService, val name: String, val host: String, val port: Int, val network: Network? = null,
) {
    val address get() = "$host:$port"
}

internal fun adbServiceName(type: AdbService, name: String): Boolean =
    validAdbGuid(name) &&
        (type != AdbService.PAIR || !name.startsWith("studio-", ignoreCase = true)) // QR pairing

/** The GUID in the authenticated peer record is adbd's DNS-SD instance name.
 * An IP match alone is insufficient, even if only one service is visible. */
internal fun List<AdbDevice>.connectionFor(guid: String, host: String, network: Network?, pairingPort: Int? = null) =
    singleOrNull { it.service == AdbService.TLS && it.name == guid && it.host == host &&
        it.port != pairingPort && (network == null || it.network == network) }

internal class AdbDiscovery(context: Context, scope: CoroutineScope, services: List<AdbService> = AdbService.entries) :
    LanDiscovery<AdbService, AdbDevice>(context, scope, services.associateWith { it.type }) {
    override fun accept(type: AdbService, name: String) = adbServiceName(type, name)

    override suspend fun resolve(type: AdbService, name: String, network: Network?, address: Inet4Address,
                                 port: Int, attributes: Map<String, ByteArray?>) =
        AdbDevice(type, name, address.hostAddress!!, port, network)

    override fun merge(devices: List<AdbDevice>) = devices.sortedWith(compareBy({ it.service }, { it.host }, { it.port }))

    /** The picker already owns a subscription. Standalone lookups must release theirs. */
    suspend fun lookup(guid: String, host: String, network: Network?, pairingPort: Int? = null): AdbDevice? {
        val temporary = !running
        if (temporary) start()
        return try {
            if (!running) return null
            withTimeoutOrNull(if (pairingPort == null) 2_000L else 5_000L) {
                snapshotFlow { devices.connectionFor(guid, host, network, pairingPort) }.first { it != null }
            }
        } finally {
            if (temporary) stop()
        }
    }
}
