package io.pocketosc.extensions

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionIndexTest {
    @Test fun parsesStableIndexEntry() {
        val entry = ExtensionIndexJson.parse(sampleEntry())
        assertEquals(ExtensionIndexChannel.STABLE, entry.channel)
        assertEquals("org.example.indexed", entry.manifest.id)
        assertEquals(1234L, entry.sizeBytes)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonHttpsDownloadUrl() {
        ExtensionIndexJson.parse(sampleEntry().put("downloadUrl", "http://example.org/a.pocketoscx"))
    }

    @Test fun parsesTheThreeChannelCatalogAndRejectsDuplicateIds() {
        val root = JSONObject("""
            {"schemaVersion":1,"channels":{
              "stable":"channels/stable.json",
              "experimental":"channels/experimental.json",
              "archived":"channels/archived.json"
            }}
        """)
        val entry = sampleEntry()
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

    @Test fun retryTransientReadsOnceAndNeverRetryInvalidDataOrCancellation() = runBlocking {
        var calls = 0
        val result = retryExtensionGet {
            if (++calls == 1) throw java.net.SocketTimeoutException()
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(2, calls)
        calls = 0
        runCatching { retryExtensionGet<Unit>(mayRetry = { false }) { calls++; throw java.net.SocketTimeoutException() } }
        assertEquals(1, calls)
        for (failure in listOf(IllegalArgumentException(), ExtensionHttpError(404), kotlinx.coroutines.CancellationException(),
            javax.net.ssl.SSLHandshakeException("tls"), java.net.SocketException())) {
            calls = 0
            assertTrue(runCatching {
                retryExtensionGet<Unit> { calls++; throw failure }
            }.exceptionOrNull() === failure)
            assertEquals(if (failure is java.net.SocketException) 2 else 1, calls)
        }
    }

    @Test fun repositoryFetchesFixedChannelsAndCachesAValidatedSnapshot() = runBlocking {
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
        val transport = ExtensionIndexTransport { url, _, previous ->
            assertFalse(previous.known)
            requested += url
            IndexDocument(checkNotNull(responses[url]))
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

    @Test fun revalidatesEveryChannelAndCommitsOnlyCompleteSnapshots() = runBlocking {
        val source = "https://example.org/catalog/index.json"
        val root = JSONObject("""{"schemaVersion":1,"channels":{"stable":"channels/stable.json",
            "experimental":"channels/experimental.json","archived":"channels/archived.json"}}""")
        val temp = java.nio.file.Files.createTempDirectory("index").toFile()
        try {
            val cache = FileExtensionIndexCache(temp)
            var revision = 1
            var requests = 0
            val transport = ExtensionIndexTransport { url, _, previous ->
                requests++
                val name = url.substringAfterLast('/').removeSuffix(".json")
                if (revision == 1) {
                    assertFalse(previous.known)
                    val body = when (name) {
                        "index" -> root
                        "stable" -> channel(name, sampleEntry())
                        else -> channel(name)
                    }
                    IndexDocument(body, IndexRevision("tag-$name", "Tue, 29 Dec 2026 16:30:00 GMT"))
                } else {
                    assertEquals("tag-$name", previous.etag)
                    if (name == "archived" && revision == 2) throw IOException("offline")
                    if (name == "stable") IndexDocument(channel(name), IndexRevision("changed"))
                    else IndexDocument(null, previous)
                }
            }
            val repo = ExtensionIndexRepository(transport, cache, MemoryIndexSources()) { 100L + revision }
            val first = repo.refresh(source)
            assertEquals(1, first.entries.size)
            assertEquals(first, cache.read(source))
            revision++
            assertTrue(runCatching { repo.refresh(source) }.exceptionOrNull() is IOException)
            assertEquals(first, cache.read(source))
            revision++
            val result = repo.refresh(source)
            assertEquals(12, requests)
            assertTrue(result.entries.isEmpty())
            assertEquals(result, FileExtensionIndexCache(temp).read(source))
            cache.remove(source)
            assertNull(cache.read(source))
        } finally {
            temp.deleteRecursively()
        }
        Unit
    }

    @Test fun rejectsAmbiguousCatalogMetadataAndUnsolicitedCacheResponses() = runBlocking {
        for ((key, value) in mapOf("verifiedAt" to "2026-02-29", "signerSha256" to "unknown",
            "verifiedDevices" to org.json.JSONArray("""["android","android"]"""), "sizeBytes" to 2.5,
            "downloadUrl" to "https://example.org/a.pocketoscx?key=x")) {
            assertThrows(IllegalArgumentException::class.java) { ExtensionIndexJson.parse(sampleEntry().put(key, value)) }
        }
        val repo = ExtensionIndexRepository({ _, _, _ -> IndexDocument(null) }, MemoryIndexCache(), MemoryIndexSources())
        assertTrue(runCatching { repo.refresh("https://example.org/index.json") }.isFailure)
    }

    @Test fun cachedUpdatesRequireAnInstalledIdentityAndAnActionableOffer() = runBlocking {
        val source = "https://example.org/index.json"
        val cache = MemoryIndexCache()
        val repo = ExtensionIndexRepository({ _, _, _ -> error("Badges must not access the network") },
            cache, MemoryIndexSources())
        repo.addSource(source)
        val entry = ExtensionIndexJson.parse(sampleEntry())
        val record = ExtensionRecord(entry.manifest.copy(version = "0.9.0"),
            identity = ExtensionIdentity("f".repeat(64), source))
        suspend fun offered(candidate: ExtensionIndexEntry, installed: ExtensionRecord = record): Boolean {
            cache.write(ExtensionIndexSnapshot(source, listOf(candidate), 1))
            return repo.hasUpdate(listOf(installed), "0.6.7")
        }
        assertTrue(offered(entry))
        assertFalse(offered(entry.copy(channel = ExtensionIndexChannel.ARCHIVED)))
        assertFalse(offered(entry, record.copy(identity = ExtensionIdentity("c".repeat(64), "https://other.org/index.json"))))
        assertFalse(offered(entry.copy(manifest = entry.manifest.copy(minAppVersion = "0.7.0"))))
        assertFalse(offered(entry, record.copy(identity = null)))
        assertFalse(offered(entry, record.copy(manifest = entry.manifest)))
        assertFalse(offered(entry, record.copy(source = ExtensionSource.LAN)))
        val before = repo.changes.value
        repo.removeSource(source)
        assertTrue(repo.changes.value > before)
        assertFalse(repo.hasUpdate(listOf(record), "0.6.7"))
    }

    @Test fun invalidCacheIsIgnoredWithoutAnUpdateBadge() = runBlocking {
        val source = "https://example.org/index.json"
        val directory = java.nio.file.Files.createTempDirectory("index").toFile()
        try {
            val cache = FileExtensionIndexCache(directory)
            val repo = ExtensionIndexRepository({ _, _, _ -> error("No network") }, cache, MemoryIndexSources())
            repo.addSource(source)
            val entry = ExtensionIndexJson.parse(sampleEntry())
            val installed = ExtensionRecord(entry.manifest.copy(version = "0.9.0"),
                identity = ExtensionIdentity("f".repeat(64), source))
            val snapshot = ExtensionIndexSnapshot(source, listOf(entry), 1)
            cache.write(snapshot)
            assertTrue(repo.hasUpdate(listOf(installed), "0.6.8"))
            val file = directory.walk().single { it.extension == "json" }
            file.appendText("{}")
            assertNull(repo.cached(source))
            assertFalse(repo.hasUpdate(listOf(installed), "0.6.8"))
            cache.write(snapshot)
            assertEquals(snapshot, repo.cached(source))
        } finally {
            directory.deleteRecursively()
        }
        Unit
    }

    @Test fun indexSnapshotJsonRoundTripsEntriesAndSource() {
        val entry = ExtensionIndexJson.parse(sampleEntry())
        val snapshot = ExtensionIndexSnapshot("https://example.org/catalog/index.json", listOf(entry), 123456L)
        assertEquals(snapshot, ExtensionIndexSnapshotJson.parse(ExtensionIndexSnapshotJson.encode(snapshot)))
    }

    private fun sampleEntry() = JSONObject("""
        {"channel":"stable","downloadUrl":"https://example.org/a.pocketoscx","sha256":"${"a".repeat(64)}",
         "verifiedAt":"2026-12-25","verifiedDevices":["android"],
         "sizeBytes":1234,"manifest":{"id":"org.example.indexed","name":"Indexed","version":"1.0.0",
         "author":"Example","license":"MIT","sourceUrl":"https://example.org/src","minAppVersion":"0.6.7",
         "apiVersion":1,"engine":"deepl","languages":["en"],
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
