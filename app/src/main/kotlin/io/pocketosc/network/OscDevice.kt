package io.pocketosc.network

import android.net.Network
import java.net.Inet4Address

internal enum class OscService(val type: String) {
    UDP("_osc._udp."), QUERY("_oscjson._tcp.")
}

internal data class OscDevice(
    val name: String, val target: OscTarget, val service: OscService,
    val network: Network? = null, val queryPort: Int? = null,
    // Local VRChat accepts OSC on loopback but serves OSCQuery on its LAN address.
    val localAddress: Inet4Address? = null,
)

/** Only an address assigned to this device establishes locality. Even remote games can
 * advertise OSC_IP=127.0.0.1 in HOST_INFO. Keep the discovered UDP port in either case. */
internal fun OscDevice.routeLocal(ownsAddress: (Inet4Address, Network?) -> Boolean): OscDevice {
    val address = target.endpoint?.address as? Inet4Address ?: return this
    if (!address.isSiteLocalAddress || !ownsAddress(address, network)) return this
    return copy(target = target.copy(host = LOCAL_OSC_HOST), localAddress = address)
}

/** Older installs may have saved the headset's own Wi-Fi address. Match only its advertised port. */
internal fun OscTarget.localGame(devices: List<OscDevice>): OscTarget = devices.firstOrNull {
    it.localAddress?.hostAddress == host && it.target.port == port && it.target.host == LOCAL_OSC_HOST
}?.target ?: this

internal fun isVrChatService(name: String): Boolean = name.equals("VRChat", ignoreCase = true) ||
    listOf("VRChat-Client", "VRChat Client").any { name.startsWith(it, ignoreCase = true) }

/** The UDP advertisement has the actual receiving port. Group it with any OSCQuery record. */
internal fun oscDevices(records: Collection<OscDevice>): List<OscDevice> = records
    .sortedWith(compareBy<OscDevice>({ it.service }, { it.name }, { it.target.port }))
    .groupBy { Triple(it.name.lowercase(), it.target.host, it.network) }
    .values.map { services ->
        val device = services.first()
        // Never use a query endpoint from another game instance, port or LAN.
        val query = services.filter { it.target == device.target }.mapNotNull { it.queryPort }.distinct().singleOrNull()
        device.copy(queryPort = query)
    }
    .sortedWith(compareBy({ it.name.lowercase() }, { it.target.host }, { it.target.port }))

/** No fallback to another VRChat service when the selected host or UDP port differs. */
internal fun faceQueryDevice(devices: List<OscDevice>, target: OscTarget): OscDevice? =
    devices.singleOrNull { it.target == target }?.takeIf {
        isVrChatService(it.name) && (it.queryPort ?: 0) in 1..65535 &&
            target.endpoint?.address?.isSiteLocalAddress == true
    }

internal fun preferredOscDevice(devices: List<OscDevice>, name: String?, previous: OscTarget?): OscDevice? {
    val target = previous?.localGame(devices)
    val named = if (name == null) emptyList() else devices.filter { it.name.equals(name, ignoreCase = true) }
    return named.singleOrNull { it.target == target } ?: named.singleOrNull()
        ?: devices.singleOrNull { it.target == target } ?: devices.singleOrNull()
}
