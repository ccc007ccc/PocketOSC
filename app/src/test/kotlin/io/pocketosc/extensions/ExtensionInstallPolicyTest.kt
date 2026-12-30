package io.pocketosc.extensions

import org.junit.Assert.*
import org.junit.Test

class ExtensionInstallPolicyTest {
    private val entry = indexedPackage(1)
    private val source = "https://example.org/index.json"
    private val old = ExtensionRecord(entry.manifest, ExtensionStatus.DISABLED,
        identity = ExtensionIdentity(entry.sha256, source))
    private val next = entry.manifest.copy(version = "1.2.0")

    @Test fun upgradesRequireTheSameSourceAndEngine() {
        val records = listOf(old)
        fun offer(candidate: ExtensionManifest) = candidate.offer(records, "0.6.8", source, entry.sha256)
        assertEquals(ExtensionOffer.CURRENT, offer(entry.manifest))
        assertEquals(ExtensionOffer.UPDATE, offer(next))
        assertEquals(ExtensionOffer.OLDER, offer(entry.manifest.copy(version = "0.9.0")))
        assertEquals(ExtensionOffer.INCOMPATIBLE, offer(next.copy(minAppVersion = "0.7.0")))
        assertEquals(ExtensionOffer.INCOMPATIBLE, offer(next.copy(engine = "unknown")))
        assertEquals(ExtensionOffer.INCOMPATIBLE, offer(next.copy(apiVersion = 2)))
        assertEquals(ExtensionOffer.CONFLICT, offer(entry.manifest.copy(name = "different")))
        assertEquals(ExtensionOffer.CONFLICT, entry.manifest.offer(records, "0.6.8", source, "b".repeat(64)))
        assertEquals(ExtensionOffer.CONFLICT, next.offer(records, "0.6.8"))
        assertEquals(ExtensionOffer.CONFLICT, next.offer(records, "0.6.8", "https://example.org/other"))
        assertEquals(ExtensionOffer.CONFLICT, offer(next.copy(engine = "deepl", languages = listOf("en"),
            runtimes = setOf(ExtensionRuntime.CLOUD))))
        assertEquals(ExtensionOffer.INSTALL, next.offer(emptyList(), "0.6.8", source))
    }

    @Test fun updateCannotOrphanAnInstalledLanguage() {
        val vosk = entry.manifest.copy(engine = "vosk", languages = listOf("zh-CN", "en-US"),
            capabilities = setOf(ExtensionCapability.SPEECH_RECOGNITION),
            runtimes = setOf(ExtensionRuntime.OFFLINE, ExtensionRuntime.LAN))
        val records = listOf(old.copy(manifest = vosk))
        val candidate = vosk.copy(version = "2.0.0")
        assertEquals(ExtensionOffer.CONFLICT, candidate.copy(languages = listOf("zh-CN")).offer(records, "0.6.8", source))
        assertEquals(ExtensionOffer.UPDATE, candidate.offer(records, "0.6.8", source))
    }
}
