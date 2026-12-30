package io.pocketosc.extensions

import io.pocketosc.network.decodeJsonObject
import java.net.URI
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

internal const val POCKETOSC_CATALOG = "https://raw.githubusercontent.com/ccc007ccc/PocketOSC-extension-index/main/index.json"

enum class ExtensionIndexChannel { STABLE, EXPERIMENTAL, ARCHIVED }

data class ExtensionIndexEntry(
    val manifest: ExtensionManifest,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val channel: ExtensionIndexChannel,
    val signerSha256: String,
    val verifiedAt: String,
    val verifiedDevices: List<String>,
) {
    init {
        require(validHttpsUrl(downloadUrl)) { "Invalid extension download URL" }
        require(SHA256_HEX.matches(sha256) && SHA256_HEX.matches(signerSha256))
        require(sizeBytes in 1..MAX_EXTENSION_PACKAGE_BYTES)
        require(manifest.packageName.isNotBlank() && manifest.serviceClass.isNotBlank())
        require(manifest.license.isNotBlank() && manifest.author.isNotBlank() && manifest.sourceUrl.isNotBlank())
        require(manifest.minAppVersion.isNotBlank())
        require(verifiedAt.length == 10 && runCatching { LocalDate.parse(verifiedAt).year > 0 }.getOrDefault(false))
        require(verifiedDevices.isNotEmpty() && verifiedDevices.distinct().size == verifiedDevices.size)
        require(verifiedDevices.all { it in setOf("android", "quest", "pico") })
        if (channel == ExtensionIndexChannel.STABLE) {
            require(io.pocketosc.updates.SemanticVersion.parse(manifest.version)?.preview == false)
        }
    }
}

object ExtensionIndexJson {
    fun parse(value: String): ExtensionIndexEntry = parse(decodeJsonObject(value.toByteArray()))

    fun parse(json: JSONObject): ExtensionIndexEntry {
        val allowed = setOf("channel", "downloadUrl", "sha256", "sizeBytes", "verifiedAt", "verifiedDevices", "signerSha256", "manifest")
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
            downloadUrl = json.stringField("downloadUrl"),
            sha256 = json.stringField("sha256").lowercase(),
            sizeBytes = (rawSize as Number).toLong(),
            channel = channel,
            signerSha256 = json.stringField("signerSha256").lowercase(),
            verifiedAt = json.stringField("verifiedAt"),
            verifiedDevices = requireNotNull(json.optJSONArray("verifiedDevices")).let { devices ->
                List(devices.length()) { requireNotNull(devices.opt(it) as? String) }
            },
        )
    }

    fun encode(entry: ExtensionIndexEntry): JSONObject = JSONObject().apply {
        put("channel", entry.channel.name.lowercase())
        put("downloadUrl", entry.downloadUrl)
        put("sha256", entry.sha256)
        put("sizeBytes", entry.sizeBytes)
        put("signerSha256", entry.signerSha256)
        put("verifiedAt", entry.verifiedAt)
        put("verifiedDevices", JSONArray(entry.verifiedDevices))
        put("manifest", JSONObject(ExtensionManifestJson.encode(entry.manifest)))
    }
}

data class ExtensionIndexSnapshot(
    val sourceUrl: String,
    val entries: List<ExtensionIndexEntry>,
    val fetchedAtMillis: Long,
    val revisions: Map<String, IndexRevision> = emptyMap(),
) {
    init {
        require(validHttpsUrl(sourceUrl)) {
            "Extension index URL must be a public HTTPS URL"
        }
        require(fetchedAtMillis > 0)
        require(revisions.keys.all { it == "root" || it in ExtensionIndexCatalogJson.paths.values })
        checkUniqueEntries(entries)
    }
}

private fun checkUniqueEntries(entries: List<ExtensionIndexEntry>) {
    require(entries.map { it.manifest.id }.distinct().size == entries.size) { "Duplicate extension ID in index" }
    require(entries.map { it.manifest.packageName }.distinct().size == entries.size) { "Duplicate package in index" }
}

/** Parses the root document and its three fixed channel documents. */
object ExtensionIndexCatalogJson {
    internal val paths = ExtensionIndexChannel.entries.associateWith { "channels/${it.name.lowercase()}.json" }
    private val channelNames = paths.keys.map { it.name.lowercase() }.toSet()

    private fun schemaVersionOne(json: JSONObject): Boolean = json.opt("schemaVersion") == 1

    fun channelPaths(root: JSONObject): Map<ExtensionIndexChannel, String> {
        require(root.keys().asSequence().toSet() == setOf("schemaVersion", "channels")) {
            "Extension index contains unknown fields"
        }
        require(schemaVersionOne(root)) { "Unsupported extension index schema" }
        val channels = root.getJSONObject("channels")
        require(channels.keys().asSequence().toSet() == channelNames) { "Extension index channel set is invalid" }
        for ((channel, path) in paths) require(channels.opt(channel.name.lowercase()) == path)
        return paths
    }

    fun parse(root: JSONObject, channelDocuments: Map<ExtensionIndexChannel, JSONObject>): List<ExtensionIndexEntry> {
        require(channelDocuments.keys == channelPaths(root).keys) { "Missing extension index channel" }
        return paths.keys.flatMap { parseChannel(it, channelDocuments.getValue(it)) }.also(::checkUniqueEntries)
    }

    internal fun parseChannel(channel: ExtensionIndexChannel, document: JSONObject): List<ExtensionIndexEntry> {
        require(document.keys().asSequence().toSet() == setOf("schemaVersion", "channel", "entries"))
        require(schemaVersionOne(document) && document.opt("channel") == channel.name.lowercase())
        val list = document.getJSONArray("entries")
        return List(list.length()) { index ->
            ExtensionIndexJson.parse(list.getJSONObject(index)).also { require(it.channel == channel) }
        }
    }
}

object ExtensionIndexSnapshotJson {
    fun encode(snapshot: ExtensionIndexSnapshot): String = JSONObject().apply {
        put("schemaVersion", 1)
        put("sourceUrl", snapshot.sourceUrl)
        put("fetchedAtMillis", snapshot.fetchedAtMillis)
        put("revisions", JSONObject().apply {
            for ((key, value) in snapshot.revisions)
                put(key, JSONObject().put("etag", value.etag).put("modified", value.modified))
        })
        put("entries", JSONArray().apply { snapshot.entries.forEach { put(ExtensionIndexJson.encode(it)) } })
    }.toString()

    fun parse(value: String): ExtensionIndexSnapshot = parse(value.toByteArray())

    internal fun parse(bytes: ByteArray): ExtensionIndexSnapshot {
        val json = decodeJsonObject(bytes)
        require(json.keys().asSequence().toSet() == setOf("schemaVersion", "sourceUrl", "fetchedAtMillis", "entries", "revisions"))
        require(json.opt("schemaVersion") == 1) { "Unsupported cached index schema" }
        val entries = json.getJSONArray("entries").let { array ->
            buildList { for (index in 0 until array.length()) add(ExtensionIndexJson.parse(array.getJSONObject(index))) }
        }
        val revisions = json.getJSONObject("revisions").let { headers ->
            headers.keys().asSequence().associateWith { key ->
                val values = headers.getJSONObject(key)
                IndexRevision(values.stringField("etag"), values.stringField("modified"))
            }
        }
        val fetchedAt = json.get("fetchedAtMillis")
        require(fetchedAt is Int || fetchedAt is Long)
        return ExtensionIndexSnapshot(json.stringField("sourceUrl"), entries, (fetchedAt as Number).toLong(), revisions)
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
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    fun sources(): List<String> = sourcesStore.readAll()

    /** Cache-only. An archived, incompatible or differently signed entry cannot earn an update badge. */
    suspend fun hasUpdate(records: List<ExtensionRecord>, hostVersion: String): Boolean {
        val installed = records.filter { it.source == ExtensionSource.PACKAGE && it.identity != null }
        if (installed.isEmpty()) return false
        val ids = installed.mapTo(hashSetOf()) { it.routeId }
        return withContext(Dispatchers.IO) {
            sources().any { source ->
                currentCoroutineContext().ensureActive()
                cached(source)?.entries?.any { entry ->
                    entry.manifest.id in ids && entry.channel != ExtensionIndexChannel.ARCHIVED &&
                        entry.manifest.offer(installed, hostVersion, entry.signerSha256) == ExtensionOffer.UPDATE
                } == true
            }
        }
    }

    fun addSource(sourceUrl: String): Boolean {
        validateSourceUrl(sourceUrl)
        val existing = sourcesStore.readAll()
        if (sourceUrl in existing) return false
        require(existing.size < MAX_SOURCES) { "Too many extension catalogs" }
        sourcesStore.writeAll(existing + sourceUrl)
        revision.update { it + 1 }
        return true
    }

    fun removeSource(sourceUrl: String) {
        sourcesStore.writeAll(sourcesStore.readAll().filterNot { it == sourceUrl })
        cache.remove(sourceUrl)
        revision.update { it + 1 }
    }

    suspend fun refresh(sourceUrl: String): ExtensionIndexSnapshot = withContext(Dispatchers.IO) {
        val uri = validateSourceUrl(sourceUrl)
        val saved = cache.read(sourceUrl)
        val revisions = mutableMapOf<String, IndexRevision>()
        suspend fun fetch(key: String, url: String, limit: Int): JSONObject? {
            val previous = saved?.revisions?.get(key) ?: IndexRevision()
            val response = transport.get(url, limit, previous)
            require(response.body != null || previous.known) { "Unsolicited 304 response" }
            if (response.revision.known) revisions[key] = response.revision
            return response.body
        }
        fetch("root", sourceUrl, ROOT_LIMIT_BYTES)?.let(ExtensionIndexCatalogJson::channelPaths)
        // Channel files change independently of the root. Always revalidate all three.
        val entries = ExtensionIndexCatalogJson.paths.flatMap { (channel, path) ->
            val target = uri.resolve(path)
            require(target.rawAuthority == uri.rawAuthority && target.scheme == uri.scheme)
            val document = fetch(path, target.toString(), CHANNEL_LIMIT_BYTES)
            if (document == null) checkNotNull(saved).entries.filter { it.channel == channel }
            else ExtensionIndexCatalogJson.parseChannel(channel, document)
        }
        val snapshot = ExtensionIndexSnapshot(sourceUrl, entries, nowMillis(), revisions)
        currentCoroutineContext().ensureActive()
        cache.write(snapshot)
        revision.update { it + 1 }
        snapshot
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
