package io.pocketosc.ui.settings

import androidx.compose.runtime.mutableStateMapOf

internal const val UPDATE_NOTICE = "update"
internal const val EXTENSION_UPDATE_NOTICE = "extensionUpdate"

/** Feature states register by key. The navigation reads one aggregate. */
internal class SettingsNotices {
    private val active = mutableStateMapOf<String, Boolean>()

    fun set(key: String, visible: Boolean) {
        if (visible) active[key] = true else active.remove(key)
    }

    fun contains(key: String): Boolean = active[key] == true

    val hasAny: Boolean get() = active.values.any { it }
}
