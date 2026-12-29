package io.pocketosc.extensions

import org.json.JSONObject
import org.junit.Assert.assertEquals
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
}
