package io.pocketosc.extensions

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionIndexTest {
    @Test fun parsesStableIndexEntry() {
        val hash = "a".repeat(64)
        val entry = ExtensionIndexJson.parse(JSONObject("""
            {
              "channel": "stable",
              "downloadUrl": "https://example.org/extension.pocketoscx",
              "sha256": "$hash",
              "sizeBytes": 1234,
              "verifiedAt": "2026-12-30",
              "manifest": {
                "id": "org.example.indexed",
                "name": "Indexed",
                "version": "1.0.0",
                "packageName": "org.example.indexed",
                "serviceClass": "org.example.indexed.Service",
                "apiVersion": 1,
                "capabilities": ["translation"],
                "runtime": ["cloud"]
              }
            }
        """))
        assertEquals(ExtensionIndexChannel.STABLE, entry.channel)
        assertEquals("org.example.indexed", entry.manifest.id)
        assertEquals(1234L, entry.sizeBytes)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonHttpsDownloadUrl() {
        ExtensionIndexEntry(
            ExtensionManifest("org.example.indexed", "Indexed", version = "1.0.0",
                capabilities = setOf(ExtensionCapability.TRANSLATION), runtimes = setOf(ExtensionRuntime.CLOUD)),
            "http://example.org/extension.pocketoscx", "a".repeat(64), 1,
            ExtensionIndexChannel.EXPERIMENTAL)
    }

    @Test fun parsesTheThreeChannelCatalogAndRejectsDuplicateIds() {
        val root = JSONObject("""
            {"schemaVersion":1,"channels":{
              "stable":"channels/stable.json",
              "experimental":"channels/experimental.json",
              "archived":"channels/archived.json"
            }}
        """)
        val entry = JSONObject("""
            {"channel":"stable","downloadUrl":"https://example.org/a.pocketoscx","sha256":"${"a".repeat(64)}",
             "sizeBytes":1234,"manifest":{"id":"org.example.indexed","name":"Indexed","version":"1.0.0",
             "apiVersion":1,"packageName":"org.example.indexed","serviceClass":"org.example.indexed.Service",
             "capabilities":["translation"],"runtime":["cloud"]}}
        """)
        val docs = linkedMapOf<ExtensionIndexChannel, JSONObject>()
        for (channel in ExtensionIndexChannel.values()) {
            val entries = if (channel == ExtensionIndexChannel.STABLE) org.json.JSONArray().put(entry) else org.json.JSONArray()
            docs[channel] = JSONObject().put("schemaVersion", 1).put("channel", channel.name.lowercase())
                .put("entries", entries)
        }
        val parsed = ExtensionIndexCatalogJson.parse(root, docs)
        assertEquals(1, parsed.size)
        assertEquals(ExtensionIndexChannel.STABLE, parsed.single().channel)
        val duplicate = sampleEntry().put("channel", "experimental")
        docs[ExtensionIndexChannel.EXPERIMENTAL] = JSONObject().put("schemaVersion", 1)
            .put("channel", "experimental").put("entries", org.json.JSONArray().put(duplicate))
        assertThrows(IllegalArgumentException::class.java) { ExtensionIndexCatalogJson.parse(root, docs) }
    }

    @Test fun repositoryFetchesFixedChannelsAndCachesAValidatedSnapshot() = kotlinx.coroutines.runBlocking {
        val source = "https://example.org/catalog/index.json"
        val root = JSONObject("""
            {"schemaVersion":1,"channels":{
              "stable":"channels/stable.json",
              "experimental":"channels/experimental.json",
              "archived":"channels/archived.json"
            }}
        """)
        val responses = mapOf(
            source to root,
            "https://example.org/catalog/channels/stable.json" to channel("stable", sampleEntry()),
            "https://example.org/catalog/channels/experimental.json" to channel("experimental"),
            "https://example.org/catalog/channels/archived.json" to channel("archived"),
        )
        val requested = mutableListOf<String>()
        val transport = object : ExtensionIndexTransport {
            override suspend fun get(url: String, maxBytes: Int): JSONObject {
                requested += url
                return checkNotNull(responses[url])
            }
        }
        val cache = MemoryIndexCache()
        val sources = MemoryIndexSources()
        val repository = ExtensionIndexRepository(transport, cache, sources) { 123456L }
        assertTrue(repository.addSource(source))
        assertFalse(repository.addSource(source))
        val snapshot = repository.refresh(source)
        assertEquals(4, requested.size)
        assertEquals(1, snapshot.entries.size)
        assertEquals(123456L, snapshot.fetchedAtMillis)
        assertEquals(snapshot, repository.cached(source))
        assertEquals(listOf(source), repository.sources())
        repository.removeSource(source)
        assertNull(repository.cached(source))
    }

    @Test fun indexSnapshotJsonRoundTripsEntriesAndSource() {
        val entry = ExtensionIndexJson.parse(sampleEntry())
        val snapshot = ExtensionIndexSnapshot("https://example.org/catalog/index.json", listOf(entry), 123456L)
        assertEquals(snapshot, ExtensionIndexSnapshotJson.parse(ExtensionIndexSnapshotJson.encode(snapshot)))
    }

    private fun sampleEntry() = JSONObject("""
        {"channel":"stable","downloadUrl":"https://example.org/a.pocketoscx","sha256":"${"a".repeat(64)}",
         "sizeBytes":1234,"manifest":{"id":"org.example.indexed","name":"Indexed","version":"1.0.0",
             "apiVersion":1,"packageName":"org.example.indexed","serviceClass":"org.example.indexed.Service",
         "capabilities":["translation"],"runtime":["cloud"]}}
    """)

    private fun channel(name: String, vararg entries: JSONObject) = JSONObject().apply {
        put("schemaVersion", 1)
        put("channel", name)
        put("entries", org.json.JSONArray().also { list -> entries.forEach(list::put) })
    }

    private class MemoryIndexCache : ExtensionIndexCacheStore {
        private val snapshots = mutableMapOf<String, ExtensionIndexSnapshot>()
        override fun read(sourceUrl: String) = snapshots[sourceUrl]
        override fun write(snapshot: ExtensionIndexSnapshot) { snapshots[snapshot.sourceUrl] = snapshot }
        override fun remove(sourceUrl: String) { snapshots.remove(sourceUrl) }
    }

    private class MemoryIndexSources : ExtensionIndexSourceStore {
        private val values = mutableListOf<String>()
        override fun readAll() = values.toList()
        override fun writeAll(sourceUrls: List<String>) {
            values.clear()
            values.addAll(sourceUrls)
        }
    }
}
