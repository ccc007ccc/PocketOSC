package io.pocketosc.extensions

import android.content.SharedPreferences

internal class SharedPreferencesExtensionRouteStore(
    private val preferences: SharedPreferences,
) : ExtensionRouteStore {
    override fun get(key: String): String? = preferences.getString(key, null)
    override fun put(key: String, value: String?) {
        preferences.edit().apply {
            if (value == null) remove(key) else putString(key, value)
        }.apply()
    }
}
