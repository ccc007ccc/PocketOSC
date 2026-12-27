package io.pocketosc.translation

import android.net.Network
import io.pocketosc.network.readOscNode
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

internal enum class MicStatusSource(val title: String) {
    WAITING("等待游戏回传"), EVENT("OSC 事件"), QUERY("OSCQuery")
}

/** Serialize game events with query results. A newer event invalidates an in-flight reply. */
internal class MicStatusOrder(private val signal: (List<MicSignal>, Long) -> Unit,
                              private val verified: (List<MicSignal>, Long) -> Unit,
                              private val sourceChanged: (MicStatusSource) -> Unit = {}) {
    constructor(signal: (List<MicSignal>, Long) -> Unit) : this(signal, signal)

    private var revision = 0L
    private var closed = false
    private var source = MicStatusSource.WAITING

    private fun markSource(next: MicStatusSource) {
        if (next.ordinal <= source.ordinal) return
        source = next
        sourceChanged(next)
    }

    @Synchronized fun beginQuery() = revision

    @Synchronized fun completeQuery(start: Long, status: MicSignal?, nowMs: Long, observedMs: Long = nowMs): Boolean {
        if (closed || start != revision || status == null || nowMs - observedMs !in 0..MAX_QUERY_MS) return false
        revision++
        markSource(MicStatusSource.QUERY)
        verified(listOf(status), observedMs)
        return true
    }

    /**
     * The presence of a query port doesn't imply support for MuteSelf?VALUE. A game
     * that has only ever sent OSC events still uses MicGate's changes-only deadline.
     * Never downgrade after a verified reading. A lost reply must then block delivery.
     */
    @Synchronized fun eventsOnly() = !closed && source == MicStatusSource.EVENT

    @Synchronized fun receive(events: List<MicSignal>, nowMs: Long) {
        if (closed) return
        revision++
        if (events.any { it != MicSignal.AVATAR_CHANGED }) markSource(MicStatusSource.EVENT)
        signal(events, nowMs)
    }

    @Synchronized fun hasStatus() = source != MicStatusSource.WAITING

    @Synchronized fun close() { closed = true }

    private companion object { const val MAX_QUERY_MS = 1_000L }
}
