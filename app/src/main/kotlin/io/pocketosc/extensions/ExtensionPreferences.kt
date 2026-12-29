package io.pocketosc.extensions

import android.content.SharedPreferences
import androidx.core.content.edit

internal class SharedPreferencesExtensionRouteStore(
    private val preferences: SharedPreferences,
) : ExtensionRouteStore {
    override fun get(key: String): String? = preferences.getString(key, null)
    override fun put(key: String, value: String?) {
        preferences.edit {
            if (value == null) remove(key) else putString(key, value)
        }
    }
}

internal class SharedPreferencesExtensionRecordStore(
    private val preferences: SharedPreferences,
) : ExtensionRecordStore {
    override fun read(): List<ExtensionRecord> = runCatching {
        val array = org.json.JSONArray(preferences.getString(KEY, "[]"))
        buildList {
            for (index in 0 until array.length()) {
                val json = array.getJSONObject(index)
                val manifest = ExtensionManifestJson.parse(json.getJSONObject("manifest"))
                val status = runCatching { ExtensionStatus.valueOf(json.optString("status")) }
                    .getOrDefault(ExtensionStatus.UNAVAILABLE)
                add(ExtensionRecord(manifest, status,
                    routeId = json.optString("routeId", manifest.id).ifBlank { manifest.id },
                    endpoint = json.optString("endpoint").takeIf(String::isNotBlank)))
            }
        }
    }.getOrDefault(emptyList())

    override fun write(records: List<ExtensionRecord>) {
        val array = org.json.JSONArray()
        records.forEach { record ->
            array.put(org.json.JSONObject().put("manifest", org.json.JSONObject(ExtensionManifestJson.encode(record.manifest)))
                .put("status", record.status.name).put("routeId", record.routeId)
                .put("endpoint", record.endpoint))
        }
        preferences.edit { putString(KEY, array.toString()) }
    }

    private companion object { const val KEY = "installedExtensions" }
}

internal class SharedPreferencesExtensionIndexCacheStore(
    private val preferences: SharedPreferences,
) : ExtensionIndexCacheStore {
    override fun read(sourceUrl: String): ExtensionIndexSnapshot? = runCatching {
        preferences.getString(KEY_PREFIX + sourceUrl.sha256Key(), null)?.let(ExtensionIndexSnapshotJson::parse)
            ?.takeIf { it.sourceUrl == sourceUrl }
    }.getOrNull()

    override fun write(snapshot: ExtensionIndexSnapshot) {
        val value = ExtensionIndexSnapshotJson.encode(snapshot)
        require(value.length <= MAX_CACHE_CHARS) { "Extension index cache is too large" }
        preferences.edit { putString(KEY_PREFIX + snapshot.sourceUrl.sha256Key(), value) }
    }

    override fun remove(sourceUrl: String) {
        preferences.edit { remove(KEY_PREFIX + sourceUrl.sha256Key()) }
    }

    private companion object {
        const val KEY_PREFIX = "extensionIndexCache."
        const val MAX_CACHE_CHARS = 2 * 1024 * 1024
    }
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
        preferences.edit { putString(KEY, array.toString()) }
    }

    private companion object {
        const val KEY = "extensionIndexSources"
        const val MAX_SOURCES = 8
    }
}
