package io.pocketfbt

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/** Both outputs take their destination from the same immutable, validated pair. */
internal data class OscTarget(val host: String = "", val port: Int = 9000) {
    init { require(port in 1..65535) }
    val endpoint = if (host.isEmpty()) null else localEndpoint(host, port.toString())
    val label get() = if (endpoint == null) "仅本机" else "$host:$port"

    fun tracking(height: Int, points: Int) = TrackingSession.Settings(height, host, port, points)

    companion object {
        // Preserve an explicitly selected tracker, otherwise use the former chatbox pair.
        // A blank saved address in the shared format always means local tracking.
        fun restore(address: String?, port: String?, chatHost: String?, chatPort: String?, quest: String?): OscTarget {
            val chat = address.isNullOrBlank() && (chatHost != null || chatPort != null)
            val host = if (chat) chatHost?.ifBlank { null } ?: quest else address
            val udp = if (chat) chatPort else port
            return try {
                OscTarget(host.orEmpty().trim(), (udp ?: "9000").toInt())
            } catch (_: IllegalArgumentException) {
                OscTarget()
            }
        }
    }
}

internal class OscSettings(private val prefs: SharedPreferences) {
    var target by mutableStateOf(OscTarget.restore(
        prefs.getString("address", null), prefs.getString("port", null),
        prefs.getString("chatHost", null), prefs.getString("chatPort", null), prefs.getString("quest", null)
    ))
        private set

    init {
        if (prefs.contains("chatHost") || prefs.contains("chatPort")) save(target)
    }

    fun save(value: OscTarget) {
        target = value
        prefs.edit {
            putString("address", value.host)
            putString("port", value.port.toString())
            remove("chatHost")
            remove("chatPort")
        }
    }
}
