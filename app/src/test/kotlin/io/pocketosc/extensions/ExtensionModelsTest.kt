package io.pocketosc.extensions

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class ExtensionModelsTest {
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
    @Test fun manifestJsonParsesTheStableWireNames() {
        val manifest = ExtensionManifestJson.parse(JSONObject("""
            {
              "id": "org.example.cloud",
              "name": "Cloud engine",
              "version": "1.0.0",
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
    }

    @Test(expected = IllegalArgumentException::class)
    fun manifestRejectsNonHttpsSource() {
        ExtensionManifest("org.example.bad", "Bad", version = "1.0.0",
            capabilities = setOf(ExtensionCapability.TRANSLATION),
            runtimes = setOf(ExtensionRuntime.CLOUD), sourceUrl = "http://example.org")
    }
}

