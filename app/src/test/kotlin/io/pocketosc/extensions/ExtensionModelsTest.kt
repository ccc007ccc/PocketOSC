package io.pocketosc.extensions

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class ExtensionModelsTest {
    private class Store(initial: List<ExtensionRecord> = emptyList()) : ExtensionRecordStore {
        var records = initial
        var writes = 0
        override fun read() = records
        override fun write(records: List<ExtensionRecord>) { writes++; this.records = records.toList() }
    }

    @Test fun audioFrameReportsTheStandardTwentyMillisecondFrame() {
        val frame = AudioFrame(ByteArray(AudioFrame.FRAME_BYTES))
        assertEquals(20, frame.durationMs)
        assertEquals(16_000, frame.sampleRateHz)
        assertEquals(1, frame.channels)
    }

    @Test(expected = IllegalArgumentException::class)
    fun audioFrameRejectsWrongSampleRate() {
        AudioFrame(ByteArray(AudioFrame.FRAME_BYTES), sampleRateHz = 8_000)
    }

    @Test fun registryRejectsDuplicateAndTracksCapabilities() {
        val registry = ExtensionRegistry()
        val record = ExtensionRecord(ExtensionManifest("org.example.engine", "Engine", version = "1.2.3",
            capabilities = setOf(ExtensionCapability.SPEECH_RECOGNITION, ExtensionCapability.TRANSLATION),
            runtimes = setOf(ExtensionRuntime.CLOUD, ExtensionRuntime.LAN)))
        assertTrue(registry.register(record))
        assertFalse(registry.register(record))
        assertTrue(registry.supports("org.example.engine", ExtensionTask.SPEECH))
        assertTrue(registry.supports("org.example.engine", ExtensionTask.TRANSLATION))
        assertTrue(registry.updateStatus("org.example.engine", ExtensionStatus.DISABLED))
        assertFalse(registry.supports("org.example.engine", ExtensionTask.SPEECH))
    }

    @Test fun registryPersistsUpdatesAndRemovalThroughItsStore() {
        val store = Store()
        val registry = ExtensionRegistry(store)
        val first = ExtensionManifest("org.example.persist", "Persist", version = "1.0.0",
            capabilities = setOf(ExtensionCapability.TRANSLATION), runtimes = setOf(ExtensionRuntime.CLOUD))
        assertTrue(registry.register(ExtensionRecord(first)))
        val reopened = ExtensionRegistry(store)
        assertEquals("1.0.0", reopened.find(first.id)?.manifest?.version)
        assertTrue(reopened.put(ExtensionRecord(first.copy(version = "2.0.0"))))
        assertEquals("2.0.0", ExtensionRegistry(store).find(first.id)?.manifest?.version)
        assertTrue(reopened.remove(first.id))
        assertTrue(ExtensionRegistry(store).installed.isEmpty())
    }

    @Test fun reservedBuiltinIdsCannotReplaceSavedSelections() {
        val store = Store()
        val registry = ExtensionRegistry(store)
        val manifest = ExtensionManifest("builtin.offline.test.speech", "Built-in", version = "1.0.0",
            capabilities = setOf(ExtensionCapability.SPEECH_RECOGNITION), runtimes = setOf(ExtensionRuntime.OFFLINE))
        assertFalse(registry.put(ExtensionRecord(manifest)))
        assertNull(registry.find(manifest.id))
        assertTrue(store.records.isEmpty())
    }

    @Test fun lanRecordsStayTransientAndUseTheirOwnRouteIdentifiers() {
        val store = Store()
        val registry = ExtensionRegistry(store)
        val manifest = ExtensionManifest("org.example.shared", "LAN", version = "1.0.0",
            capabilities = setOf(ExtensionCapability.SPEECH_RECOGNITION), runtimes = setOf(ExtensionRuntime.LAN))
        val installed = ExtensionRecord(manifest.copy(name = "Installed"))
        assertTrue(registry.register(installed))
        val peer = ExtensionRecord(manifest, routeId = "lan:org.example.shared@192.168.1.7:4321",
            source = ExtensionSource.LAN, endpoint = "192.168.1.7:4321")
        assertTrue(registry.put(peer))
        assertTrue(registry.supports(peer.routeId, ExtensionTask.SPEECH))
        assertEquals(installed, registry.find(manifest.id))
        assertEquals(peer, registry.find(peer.routeId))
        repeat(5) { registry.put(peer) }
        registry.remove(peer.routeId)
        assertEquals(1, store.writes)
        assertEquals(listOf(installed), store.records)
    }
    @Test fun manifestJsonParsesTheStableWireNames() {
        val manifest = ExtensionManifestJson.parse(JSONObject("""
            {
              "id": "org.example.cloud",
              "name": "Cloud engine",
              "version": "1.0.0",
              "packageName": "org.example.cloud",
              "serviceClass": "org.example.cloud.Service",
              "apiVersion": 1,
              "capabilities": ["speech_recognition", "translation"],
              "runtime": ["cloud", "lan"],
              "languages": ["zh-CN", "en-US"],
              "sourceUrl": "https://example.org/extension"
            }
        """))
        assertEquals("org.example.cloud", manifest.id)
        assertEquals("org.example.cloud.Service", manifest.serviceClass)
        assertTrue(ExtensionCapability.TRANSLATION in manifest.capabilities)
        assertTrue(ExtensionRuntime.LAN in manifest.runtimes)
        assertEquals(listOf("zh-CN", "en-US"), manifest.languages)
        assertEquals(manifest, ExtensionManifestJson.parse(ExtensionManifestJson.encode(manifest)))
    }

    @Test fun packageManifestsAreStrictAndCompatibilityIsExplicit() {
        val manifest = ExtensionManifest("org.example.engine", "Engine", version = "1.2.3",
            serviceClass = "org.example.engine.Service", minAppVersion = "0.6.8",
            capabilities = setOf(ExtensionCapability.TRANSLATION), runtimes = setOf(ExtensionRuntime.CLOUD))
        assertFalse(manifest.compatibleWith("0.6.8-rc.2"))
        assertTrue(manifest.compatibleWith("0.6.8+1"))
        assertFalse(manifest.copy(apiVersion = 2).compatibleWith("1.0.0"))
        fun json() = JSONObject(ExtensionManifestJson.encode(manifest))
        for (missing in listOf("packageName", "serviceClass", "apiVersion", "runtime", "capabilities")) {
            assertThrows(IllegalArgumentException::class.java) { ExtensionManifestJson.parse(json().apply { remove(missing) }) }
        }
        for ((key, value) in mapOf("apiVersion" to "1", "id" to "builtin.cloud", "version" to "1.0.0-01",
            "sourceUrl" to "https://a@example.org", "languages" to org.json.JSONArray("""["en","en"]"""),
            "description" to 15, "minAppVersion" to "0.6")) {
            assertThrows(IllegalArgumentException::class.java) { ExtensionManifestJson.parse(json().put(key, value)) }
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun manifestRejectsNonHttpsSource() {
        ExtensionManifest("org.example.bad", "Bad", version = "1.0.0",
            capabilities = setOf(ExtensionCapability.TRANSLATION),
            runtimes = setOf(ExtensionRuntime.CLOUD), sourceUrl = "http://example.org")
    }

    @Test(expected = IllegalArgumentException::class)
    fun manifestRejectsInvalidAndroidPackageName() {
        ExtensionManifest("org.example.bad", "Bad", version = "1.0.0", packageName = "org.example.bad-name",
            serviceClass = "org.example.bad.Service", capabilities = setOf(ExtensionCapability.TRANSLATION),
            runtimes = setOf(ExtensionRuntime.CLOUD))
    }

    @Test fun lanAdvertisementRoundTripsUtf8AndRejectsUnsupportedContracts() {
        val manifest = ExtensionManifest("org.example.voice-cloud", "语音识别", version = "2.1.0",
            packageName = "org.example.voice_cloud",
            capabilities = setOf(ExtensionCapability.SPEECH_RECOGNITION),
            runtimes = setOf(ExtensionRuntime.CLOUD, ExtensionRuntime.LAN), languages = listOf("zh-CN", "en-US"))
        val fields = LanExtensionAdvertisement.attributes(manifest)
        assertEquals(manifest.id, LanExtensionAdvertisement.parse(fields)?.id)
        assertEquals(manifest.name, LanExtensionAdvertisement.parse(fields)?.name)
        assertEquals(manifest.languages, LanExtensionAdvertisement.parse(fields)?.languages)
        assertNull(LanExtensionAdvertisement.parse(fields + ("api" to "99".toByteArray())))
        assertNull(LanExtensionAdvertisement.parse(fields - "caps"))
        val implicitPackage = ExtensionManifest("org.example.name-with-dash", "Dash", version = "1.0.0",
            capabilities = setOf(ExtensionCapability.TRANSLATION), runtimes = setOf(ExtensionRuntime.CLOUD))
        assertEquals("org.example.name_with_dash", implicitPackage.packageName)
    }
}
