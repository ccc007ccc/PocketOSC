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

internal class SharedPreferencesExtensionRecordStore(
    private val preferences: SharedPreferences,
) {
    fun read(): List<ExtensionRecord> = runCatching {
        val array = org.json.JSONArray(preferences.getString(KEY, "[]"))
        buildList<ExtensionRecord> {
            for (index in 0 until array.length()) {
                // One damaged or obsolete record must not hide unrelated installations.
                val record = runCatching {
                    val json = array.getJSONObject(index)
                    val manifest = ExtensionManifestJson.parse(json.getJSONObject("manifest"))
                    val status = if (json.optString("status") == ExtensionStatus.DISABLED.name)
                        ExtensionStatus.DISABLED else ExtensionStatus.UNAVAILABLE
                    ExtensionRecord(manifest, status, identity = json.optJSONObject("identity")?.let(ExtensionIdentity::parse))
                }.getOrNull() ?: continue
                if (none { it.manifest.id == record.manifest.id || it.manifest.packageName == record.manifest.packageName })
                    add(record)
            }
        }
    }.getOrDefault(emptyList())

    fun write(records: List<ExtensionRecord>) {
        require(records.all { it.source == ExtensionSource.PACKAGE })
        val array = org.json.JSONArray()
        records.forEach { record ->
            array.put(org.json.JSONObject().put("manifest", org.json.JSONObject(ExtensionManifestJson.encode(record.manifest)))
                .put("status", record.status.name).put("identity", record.identity?.json()))
        }
        preferences.commitExtensionValue(KEY, array.toString())
    }

    private companion object { const val KEY = "installedExtensions" }
}

internal class SharedPreferencesExtensionIndexSourceStore(
    private val preferences: SharedPreferences,
) : ExtensionIndexSourceStore {
    override fun readAll(): List<String> = runCatching {
        val array = org.json.JSONArray(preferences.getString(KEY, "[]"))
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
