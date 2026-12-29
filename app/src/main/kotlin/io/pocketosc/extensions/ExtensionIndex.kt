package io.pocketosc.extensions

import java.net.URI
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

enum class ExtensionIndexChannel { STABLE, EXPERIMENTAL, ARCHIVED }

data class ExtensionIndexEntry(
    val manifest: ExtensionManifest,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val channel: ExtensionIndexChannel,
    val verifiedAt: String = "",
) {
    init {
        val uri = URI(downloadUrl)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawFragment == null) { "Extension download URL must use HTTPS" }
        require(SHA256.matches(sha256.lowercase())) { "Invalid extension package SHA-256" }
        require(sizeBytes in 1..MAX_EXTENSION_PACKAGE_BYTES) { "Extension package size is out of range" }
        require(manifest.apiVersion <= EXTENSION_API_VERSION) { "Unsupported extension API" }
    }

    private companion object {
        val SHA256 = Regex("[0-9a-f]{64}")
        const val MAX_EXTENSION_PACKAGE_BYTES = 128L * 1024 * 1024
    }
}

object ExtensionIndexJson {
    fun parse(value: String): ExtensionIndexEntry = parse(JSONObject(value))

    fun parse(json: JSONObject): ExtensionIndexEntry {
        val allowed = setOf("channel", "downloadUrl", "sha256", "sizeBytes", "verifiedAt", "manifest")
        require(json.keys().asSequence().all { it in allowed }) { "Unknown extension index field" }
        val manifest = ExtensionManifestJson.parse(json.getJSONObject("manifest"))
        val channel = when (json.getString("channel")) {
            "stable" -> ExtensionIndexChannel.STABLE
            "experimental" -> ExtensionIndexChannel.EXPERIMENTAL
            "archived" -> ExtensionIndexChannel.ARCHIVED
            else -> error("Unknown extension index channel")
        }
        val rawSize = json.get("sizeBytes")
        require(rawSize is Int || rawSize is Long) { "Extension package size must be an integer" }
        return ExtensionIndexEntry(
            manifest = manifest,
            downloadUrl = json.getString("downloadUrl"),
            sha256 = json.getString("sha256").lowercase(),
            sizeBytes = (rawSize as Number).toLong(),
            channel = channel,
            verifiedAt = json.optString("verifiedAt"),
        )
    }

    fun encode(entry: ExtensionIndexEntry): JSONObject = JSONObject().apply {
        put("channel", entry.channel.name.lowercase())
        put("downloadUrl", entry.downloadUrl)
        put("sha256", entry.sha256)
        put("sizeBytes", entry.sizeBytes)
        if (entry.verifiedAt.isNotBlank()) put("verifiedAt", entry.verifiedAt)
        put("manifest", JSONObject(ExtensionManifestJson.encode(entry.manifest)))
    }
}

data class ExtensionIndexSnapshot(
    val sourceUrl: String,
    val entries: List<ExtensionIndexEntry>,
    val fetchedAtMillis: Long,
) {
    init {
        val uri = URI(sourceUrl)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
            "Extension index URL must be a public HTTPS URL"
        }
        require(fetchedAtMillis > 0)
        require(entries.map { it.manifest.id }.distinct().size == entries.size) {
            "Duplicate extension ID in index snapshot"
        }
    }
}

/** Parses the root document and its three fixed channel documents. */
object ExtensionIndexCatalogJson {
    private val channelNames = setOf("stable", "experimental", "archived")

    private fun schemaVersionOne(json: JSONObject): Boolean = json.opt("schemaVersion") == 1

    fun channelPaths(root: JSONObject): Map<ExtensionIndexChannel, String> {
        require(root.keys().asSequence().toSet() == setOf("schemaVersion", "channels")) {
            "Extension index contains unknown fields"
        }
        require(schemaVersionOne(root)) { "Unsupported extension index schema" }
        val channels = root.getJSONObject("channels")
        require(channels.keys().asSequence().toSet() == channelNames) { "Extension index channel set is invalid" }
        return channelNames.associate { name ->
            val expectedPath = "channels/$name.json"
            require(channels.opt(name) == expectedPath) { "Invalid path for $name channel" }
            val channel = ExtensionIndexChannel.valueOf(name.uppercase())
            channel to expectedPath
        }
    }

    fun parse(root: JSONObject, channelDocuments: Map<ExtensionIndexChannel, JSONObject>): List<ExtensionIndexEntry> {
        val paths = channelPaths(root)
        require(channelDocuments.keys == paths.keys) { "Missing extension index channel" }
        val entries = buildList {
            for ((channel, _) in paths) {
                val document = channelDocuments.getValue(channel)
                require(document.keys().asSequence().toSet() == setOf("schemaVersion", "channel", "entries")) {
                    "Extension channel contains unknown fields"
                }
                require(schemaVersionOne(document)) { "Unsupported $channel channel schema" }
                require(document.opt("channel") == channel.name.lowercase()) { "Mismatched extension channel" }
                val list = document.getJSONArray("entries")
                for (index in 0 until list.length()) {
                    val entry = ExtensionIndexJson.parse(list.getJSONObject(index))
                    require(entry.channel == channel) { "Entry channel does not match its index file" }
                    require(entry.manifest.apiVersion <= EXTENSION_API_VERSION) { "Unsupported extension API" }
                    add(entry)
                }
            }
        }
        require(entries.map { it.manifest.id }.distinct().size == entries.size) { "Duplicate extension ID in index" }
        return entries
    }
}

object ExtensionIndexSnapshotJson {
    fun encode(snapshot: ExtensionIndexSnapshot): String = JSONObject().apply {
        put("schemaVersion", 1)
        put("sourceUrl", snapshot.sourceUrl)
        put("fetchedAtMillis", snapshot.fetchedAtMillis)
        put("entries", JSONArray().apply { snapshot.entries.forEach { put(ExtensionIndexJson.encode(it)) } })
    }.toString()

    fun parse(value: String): ExtensionIndexSnapshot {
        val json = JSONObject(value)
        require(json.keys().asSequence().toSet() == setOf("schemaVersion", "sourceUrl", "fetchedAtMillis", "entries"))
        require(json.opt("schemaVersion") == 1) { "Unsupported cached index schema" }
        val entries = json.getJSONArray("entries").let { array ->
            buildList { for (index in 0 until array.length()) add(ExtensionIndexJson.parse(array.getJSONObject(index))) }
        }
        return ExtensionIndexSnapshot(json.getString("sourceUrl"), entries, json.getLong("fetchedAtMillis"))
    }
}

internal interface ExtensionIndexCacheStore {
    fun read(sourceUrl: String): ExtensionIndexSnapshot?
    fun write(snapshot: ExtensionIndexSnapshot)
    fun remove(sourceUrl: String)
}

internal interface ExtensionIndexSourceStore {
    fun readAll(): List<String>
    fun writeAll(sourceUrls: List<String>)
}

internal class ExtensionIndexRepository(
    private val transport: ExtensionIndexTransport,
    private val cache: ExtensionIndexCacheStore,
    private val sourcesStore: ExtensionIndexSourceStore,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    fun sources(): List<String> = sourcesStore.readAll()

    fun addSource(sourceUrl: String): Boolean {
        validateSourceUrl(sourceUrl)
        val existing = sourcesStore.readAll()
        if (sourceUrl in existing) return false
        require(existing.size < MAX_SOURCES) { "Too many extension catalogs" }
        sourcesStore.writeAll(existing + sourceUrl)
        return true
    }

    fun removeSource(sourceUrl: String) {
        sourcesStore.writeAll(sourcesStore.readAll().filterNot { it == sourceUrl })
        cache.remove(sourceUrl)
    }

    suspend fun refresh(sourceUrl: String): ExtensionIndexSnapshot {
        val uri = validateSourceUrl(sourceUrl)
        val root = transport.get(sourceUrl, ROOT_LIMIT_BYTES)
        val paths = ExtensionIndexCatalogJson.channelPaths(root)
        val channelDocuments = paths.mapValues { (_, path) ->
            val channelUrl = uri.resolve(path).toString()
            require(URI(channelUrl).host == uri.host && URI(channelUrl).scheme == uri.scheme) {
                "Extension channel URL changed its origin"
            }
            transport.get(channelUrl, CHANNEL_LIMIT_BYTES)
        }
        val entries = ExtensionIndexCatalogJson.parse(root, channelDocuments)
        val snapshot = ExtensionIndexSnapshot(sourceUrl, entries, nowMillis())
        cache.write(snapshot)
        return snapshot
    }

    fun cached(sourceUrl: String): ExtensionIndexSnapshot? = cache.read(sourceUrl)

    private fun validateSourceUrl(sourceUrl: String): URI {
        val snapshot = ExtensionIndexSnapshot(sourceUrl, emptyList(), 1)
        return URI(snapshot.sourceUrl)
    }

    private companion object {
        const val ROOT_LIMIT_BYTES = 32 * 1024
        const val CHANNEL_LIMIT_BYTES = 512 * 1024
        const val MAX_SOURCES = 8
    }
}

internal fun String.sha256Key(): String = MessageDigest.getInstance("SHA-256")
    .digest(toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
