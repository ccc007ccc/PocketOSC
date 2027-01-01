package io.pocketosc.network

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import io.pocketosc.TrackingSession
import io.pocketosc.core.TrackerSelection

internal const val LOCAL_OSC_HOST = "127.0.0.1"

/** Both outputs take their destination from the same immutable, validated pair. */
internal data class OscTarget(val host: String = "", val port: Int = VRC_OSC_PORT) {
    init { require(port in 1..65535) }
    val endpoint = if (host.isEmpty()) null else localEndpoint(host, port.toString())
    val label get() = if (endpoint == null) "未设置" else "$host:$port"

    fun tracking(height: Int, points: Int) = TrackingSession.Settings(height, host, port, points)

    fun tracking(height: Int, selection: TrackerSelection) = TrackingSession.Settings(height, host, port, selection)

    companion object {
        // Preserve an explicitly selected tracker, otherwise use the former chatbox pair.
        // A blank saved address in the shared format always means local tracking.
        fun restore(address: String?, port: String?, chatHost: String?, chatPort: String?, quest: String?): OscTarget {
            val chat = address.isNullOrBlank() && (chatHost != null || chatPort != null)
            val host = if (chat) chatHost?.ifBlank { null } ?: quest else address
            val udp = if (chat) chatPort else port
            return try {
                OscTarget(host.orEmpty().trim(), udp?.toInt() ?: VRC_OSC_PORT)
            } catch (_: IllegalArgumentException) {
                OscTarget()
            }
        }
    }
}

internal class OscSettings(private val prefs: SharedPreferences) {
    private val saved = OscTarget.restore(
        prefs.getString("address", null), prefs.getString("port", null),
        prefs.getString("chatHost", null), prefs.getString("chatPort", null), prefs.getString("quest", null)
    )
    var automatic by mutableStateOf(prefs.getBoolean("oscAutomatic", saved.host.isEmpty() && !prefs.contains("address")))
        private set
    var target by mutableStateOf(if (automatic) OscTarget() else saved)
        private set
    private var previousName = prefs.getString("oscDeviceName", null)
    private var previousTarget = OscTarget.restore(prefs.getString("oscDeviceHost", null),
        prefs.getString("oscDevicePort", null), null, null, null).takeIf { it.endpoint != null } ?:
        saved.takeIf { it.endpoint != null }

    fun preferred(devices: List<OscDevice>) = preferredOscDevice(devices, previousName, previousTarget)

    /** Keep the user's stored manual address intact. Only the live session uses loopback. */
    fun matchLocalGame(devices: List<OscDevice>) {
        if (!automatic) target = target.localGame(devices)
    }

    fun applyDiscovery(device: OscDevice?) {
        if (!automatic) return
        target = device?.target ?: OscTarget()
        if (device != null) remember(device.target, device.name)
    }

    fun enableDiscovery() {
        if (automatic) return
        automatic = true
        target = OscTarget()
        prefs.edit { putBoolean("oscAutomatic", true) }
    }

    fun select(device: OscDevice) {
        enableDiscovery()
        applyDiscovery(device)
    }

    private fun remember(value: OscTarget, name: String?) {
        if (previousTarget == value && previousName == name) return
        previousName = name
        previousTarget = value
        prefs.edit {
            if (name == null) remove("oscDeviceName") else putString("oscDeviceName", name)
            putString("oscDeviceHost", value.host)
            putString("oscDevicePort", value.port.toString())
        }
    }

    init {
        if (prefs.contains("chatHost") || prefs.contains("chatPort")) save(saved)
    }

    fun save(value: OscTarget) {
        automatic = false
        if (value.endpoint != null && value != previousTarget) remember(value, null)
        target = value
        prefs.edit {
            putBoolean("oscAutomatic", false)
            putString("address", value.host)
            putString("port", value.port.toString())
            remove("chatHost")
            remove("chatPort")
        }
    }
}
