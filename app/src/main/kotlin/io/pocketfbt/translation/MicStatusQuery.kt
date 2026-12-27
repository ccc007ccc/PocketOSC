package io.pocketfbt.translation

import android.net.Network
import io.pocketfbt.readOscNode
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address

internal fun queryMicStatus(network: Network?, address: Inet4Address, port: Int): MicSignal? = try {
    readOscNode(network, address, port, "$MUTE_ADDRESS?VALUE")?.let(::micNodeStatus)
} catch (_: IOException) { null }
catch (_: JSONException) { null }
catch (_: SecurityException) { null }

internal fun micNodeStatus(node: JSONObject): MicSignal? {
    // VRChat labels the parameter type "T" even when VALUE is [false].
    if (node.has("FULL_PATH") && node.optString("FULL_PATH") != MUTE_ADDRESS) return null
    val values = node.optJSONArray("VALUE")?.takeIf { it.length() == 1 } ?: return null
    return when (values.opt(0)) {
        true -> MicSignal.MUTED
        false -> MicSignal.OPEN
        else -> null
    }
}

/** Serialize game events with query results. A newer event invalidates an in-flight reply. */
internal class MicStatusOrder(private val signal: (List<MicSignal>, Long) -> Unit,
                              private val verified: (List<MicSignal>, Long) -> Unit) {
    constructor(signal: (List<MicSignal>, Long) -> Unit) : this(signal, signal)

    private var revision = 0L
    private var closed = false
    private var received = false

    @Synchronized fun beginQuery() = revision

    @Synchronized fun completeQuery(start: Long, status: MicSignal?, nowMs: Long): Boolean {
        if (closed || start != revision || status == null) return false
        revision++
        received = true
        verified(listOf(status), nowMs)
        return true
    }

    @Synchronized fun receive(events: List<MicSignal>, nowMs: Long) {
        if (closed) return
        revision++
        if (events.any { it != MicSignal.AVATAR_CHANGED }) received = true
        signal(events, nowMs)
    }

    @Synchronized fun hasStatus() = received

    @Synchronized fun close() { closed = true }
}
