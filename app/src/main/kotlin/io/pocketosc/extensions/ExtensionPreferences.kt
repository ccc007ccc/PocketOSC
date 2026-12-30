package io.pocketosc.extensions

import android.annotation.SuppressLint
import android.content.SharedPreferences
import androidx.core.content.edit

/** User-visible package operations must not succeed until the disk write succeeds. */
@SuppressLint("UseKtx") // SharedPreferences.edit(commit = true) discards the success flag.
internal fun SharedPreferences.commitExtensionValue(key: String, value: String?) {
    val previous = getString(key, null)
    if (!edit().putString(key, value).commit()) {
        // A failed SharedPreferences commit still modifies its in-process cache.
        edit { putString(key, previous) }
        error("Unable to persist extension settings")
    }
}

internal class SharedPreferencesExtensionRouteStore(
    private val preferences: SharedPreferences,
) : ExtensionRouteStore {
    override fun get(key: String): String? = preferences.getString(key, null)
    @SuppressLint("UseKtx") // Never report a choice that could disappear on immediate process death.
    override fun save(speech: String?, translation: String?): Boolean {
        val oldSpeech = get(ExtensionRouting.SPEECH_KEY)
        val oldText = get(ExtensionRouting.TRANSLATION_KEY)
        if (preferences.edit().putString(ExtensionRouting.SPEECH_KEY, speech)
                .putString(ExtensionRouting.TRANSLATION_KEY, translation).commit()) return true
        preferences.edit {
            putString(ExtensionRouting.SPEECH_KEY, oldSpeech)
            putString(ExtensionRouting.TRANSLATION_KEY, oldText)
        }
        return false
    }
}

internal class SharedPreferencesExtensionIndexSourceStore(
    private val preferences: SharedPreferences,
) : ExtensionIndexSourceStore {
    override fun readAll(): List<String> = runCatching {
        val array = org.json.JSONArray(preferences.getString(KEY, "[\"$POCKETOSC_CATALOG\"]"))
        buildList {
            for (index in 0 until array.length()) {
                val url = array.getString(index)
                if (runCatching { ExtensionIndexSnapshot(url, emptyList(), 1) }.isSuccess && url !in this) add(url)
            }
        }.take(MAX_SOURCES)
    }.getOrDefault(emptyList())

    override fun writeAll(sourceUrls: List<String>) {
        require(sourceUrls.size <= MAX_SOURCES && sourceUrls.distinct().size == sourceUrls.size)
        sourceUrls.forEach { ExtensionIndexSnapshot(it, emptyList(), 1) }
        val array = org.json.JSONArray().apply { sourceUrls.forEach(::put) }
        preferences.commitExtensionValue(KEY, array.toString())
    }

    private companion object {
        const val KEY = "extensionIndexSources"
        const val MAX_SOURCES = 8
    }
}
