package io.pocketosc.network

import android.net.Network

internal enum class OscService(val type: String) {
    UDP("_osc._udp."), QUERY("_oscjson._tcp.")
}

internal data class OscDevice(
    val name: String, val target: OscTarget, val service: OscService,
    val network: Network? = null, val queryPort: Int? = null,
)

internal fun isVrChatService(name: String): Boolean = name.equals("VRChat", ignoreCase = true) ||
    listOf("VRChat-Client", "VRChat Client").any { name.startsWith(it, ignoreCase = true) }

/** The UDP advertisement has the actual receiving port. Group it with any OSCQuery record. */
internal fun oscDevices(records: Collection<OscDevice>): List<OscDevice> = records
    .sortedWith(compareBy<OscDevice>({ it.service }, { it.name }, { it.target.port }))
    .groupBy { Triple(it.name.lowercase(), it.target.host, it.network) }
    .values.map { group ->
        // Keep the query endpoint with its original instance and LAN, not just the host IP.
        val queryPort = group.mapNotNull { it.queryPort }.distinct().singleOrNull()
        group.first().copy(queryPort = queryPort)
    }
    .sortedWith(compareBy({ it.name.lowercase() }, { it.target.host }, { it.target.port }))

internal fun preferredOscDevice(devices: List<OscDevice>, name: String?, previous: OscTarget?): OscDevice? {
    val named = if (name == null) emptyList() else devices.filter { it.name.equals(name, ignoreCase = true) }
    return named.singleOrNull { it.target == previous } ?: named.singleOrNull()
        ?: devices.singleOrNull { it.target == previous } ?: devices.singleOrNull()
}
