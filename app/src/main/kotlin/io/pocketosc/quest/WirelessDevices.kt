package io.pocketosc.quest

import io.pocketosc.network.localAddress
import org.json.JSONArray
import org.json.JSONException

/** Only the pairing exchange supplies a GUID. A missing port means adbd hasn't announced
 * its connection port yet. A manually connected TLS endpoint may have no known GUID. */
internal data class WirelessDevice(val host: String, val port: Int?, val guid: String?)

internal class WirelessDevices(encoded: String?) {
    private val recent = mutableListOf<WirelessDevice>()

    init {
        val items = try { JSONArray(encoded ?: "[]") } catch (_: JSONException) { JSONArray() }
        for (i in minOf(items.length(), LIMIT) - 1 downTo 0) {
            val row = items.optJSONArray(i) ?: continue
            if (row.length() != 3) continue
            val host = row.opt(0) as? String ?: continue
            try { if (localAddress(host).hostAddress != host) continue }
            catch (_: IllegalArgumentException) { continue }
            // Never turn a malformed port into a pending pairing.
            val port = if (row.isNull(1)) null else (row.opt(1) as? Int)?.takeIf { it in 1..65535 } ?: continue
            val guid = if (row.isNull(2)) null else (row.opt(2) as? String)?.takeIf(::validAdbGuid) ?: continue
            if (port != null || guid != null) remember(WirelessDevice(host, port, guid))
        }
    }

    fun known(device: AdbDevice) = device.service == AdbService.TLS && recent.any { it.guid == device.name }

    /** A picked service takes precedence over a pending manual entry. Never downgrade a
     * confirmed TLS endpoint or redirect a newly entered port to a different listener. */
    fun target(host: String, port: Int, picked: AdbDevice?): WirelessDevice? {
        if (picked?.service == AdbService.TLS) {
            return WirelessDevice(host, port, picked.name.takeIf { known(picked) })
        }
        recent.firstOrNull { it.host == host && it.port == port }?.let { return it }
        if (picked != null) return null
        return recent.firstOrNull { it.host == host && it.port == null }
    }

    fun remember(device: WirelessDevice) {
        recent.removeAll { it.host == device.host && it.port == device.port || it.guid != null && it.guid == device.guid }
        recent.add(0, device)
        if (recent.size > LIMIT) recent.removeAt(recent.lastIndex)
    }

    fun encode(): String = JSONArray().apply {
        for (device in recent) put(JSONArray().put(device.host).put(device.port).put(device.guid))
    }.toString()

    private companion object { const val LIMIT = 32 }
}
