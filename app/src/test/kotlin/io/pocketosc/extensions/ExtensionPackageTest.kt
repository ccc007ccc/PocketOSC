package io.pocketosc.extensions

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.json.JSONObject
import org.junit.Test

internal fun indexedPackage(size: Long, digest: String = "a".repeat(64)) = ExtensionIndexEntry(
    manifest = ExtensionManifest(
        id = "org.example.package", name = "Package", version = "1.0.0",
        engine = "dictionary",
        capabilities = setOf(ExtensionCapability.TRANSLATION), runtimes = setOf(ExtensionRuntime.OFFLINE),
        languages = listOf("en-US"), author = "Example", license = "MIT",
        sourceUrl = "https://example.org/src", minAppVersion = "0.6.8",
    ),
    downloadUrl = "https://example.org/download/package.pocketoscx", sha256 = digest, sizeBytes = size,
    channel = ExtensionIndexChannel.STABLE,
    verifiedAt = "2026-12-25", verifiedDevices = listOf("android"),
)

class ExtensionPackageTest {
    @get:Rule val temp = TemporaryFolder()

    private val manifest = indexedPackage(1).manifest
    private fun descriptor(version: String = "1.0.0") = JSONObject().put("format", 1)
        .put("manifest", JSONObject(ExtensionManifestJson.encode(manifest.copy(version = version))))
        .put("config", JSONObject("""{"translations":{"en-US":{"你好":"hello"}}}"""))
    private fun read(json: JSONObject) = readExtension(json.toString().byteInputStream())
    private fun reject(text: String) {
        assertThrows(Exception::class.java) { readExtension(text.byteInputStream()) }
    }

    @Test fun indexedPackageBindsManifestDigestAndExactSize() {
        val bytes = descriptor().toString().toByteArray()
        val entry = indexedPackage(bytes.size.toLong(), bytes.extensionDigest())
        val info = readExtension(bytes.inputStream(), entry)
        assertArrayEquals(bytes, info.bytes)
        assertEquals("hello", (info.config as ProviderConfig.Dictionary).translations["en-US" to "你好"])
        for (wrong in listOf(entry.copy(sizeBytes = entry.sizeBytes + 1), entry.copy(sizeBytes = entry.sizeBytes - 1),
            entry.copy(sha256 = "f".repeat(64)), entry.copy(channel = ExtensionIndexChannel.ARCHIVED),
            entry.copy(manifest = manifest.copy(name = "Other")))) {
            assertThrows(IllegalArgumentException::class.java) { readExtension(bytes.inputStream(), wrong) }
        }
    }

    @Test fun rejectsExecutablesUnknownKeysAndForeignConfigurations() {
        reject("PK\u0003\u0004application.apk")
        reject(descriptor().put("code", "classes.dex").toString())
        for ((key, value) in mapOf("engine" to "unknown", "apiVersion" to 2, "packageName" to "org.example",
            "name" to "A\nB", "id" to "../test", "license" to "", "engineUrl" to "https://example.org")) {
            reject(descriptor().apply { getJSONObject("manifest").put(key, value) }.toString())
        }
        for (config in listOf("""{"url":"https://example.org"}""", """{"translations":{"en-US":{}}}""",
            """{"translations":{"en-US":{"hello":" "}}}""", """{"translations":{"en-US":{"x":"y"}},"file":"lib.so"}"""))
            reject(descriptor().put("config", JSONObject(config)).toString())
    }

    @Test fun rejectsMalformedAmbiguousAndOversizedJsonAndPropagatesCancellation() {
        val valid = descriptor().toString()
        for (bad in listOf(valid + "{}", valid.replaceFirst("{", """{"format":1,"""),
            valid.replace("hello", """hello","你好":"other"""), valid.replaceFirst("{", "{/*comment*/"),
            valid.replace("\"format\":1", "\"format\":1.0"), " ".repeat(MAX_EXTENSION_PACKAGE_BYTES.toInt()) + valid,
            "{\"deep\":" + "[".repeat(32) + "1" + "]".repeat(32) + "}")) reject(bad)
        assertThrows(Exception::class.java) { readExtension((valid.toByteArray() + 0xff.toByte()).inputStream()) }
        assertThrows(CancellationException::class.java) {
            readExtension(valid.byteInputStream(), checkActive = { throw CancellationException() })
        }
    }

    @Test fun offlinePacksMustMatchLanguagesAndTheAuditedGraph() {
        val offline = manifest.copy(engine = "vosk", languages = listOf("en-US"),
            capabilities = setOf(ExtensionCapability.SPEECH_RECOGNITION),
            runtimes = setOf(ExtensionRuntime.OFFLINE, ExtensionRuntime.LAN))
        val json = descriptor().put("manifest", JSONObject(ExtensionManifestJson.encode(offline)))
            .put("config", JSONObject("""{"models":["vosk-model-small-en-us-0.15"]}"""))
        assertEquals("en-US", read(json).packs.single().language)
        json.getJSONObject("config").put("models", org.json.JSONArray("""["../escape"]"""))
        reject(json.toString())
        val chinese = offline.copy(engine = "wetype-ctc", languages = listOf("zh-CN"))
        json.put("manifest", JSONObject(ExtensionManifestJson.encode(chinese)))
        json.getJSONObject("config").put("models", org.json.JSONArray(listOf(chinese.modelPacks().single().folder)))
            .put("graph", "eJzLSM3JyQcABiwCFQ==")
        reject(json.toString())
    }

    @Test fun restartAndUpgradePreserveStateAndRejectStaleRevisions() {
        val files = ExtensionFiles(temp.root)
        val first = files.install(read(descriptor()), null, "0.6.8")
        val disabled = files.refresh(first, false)
        val dir = files.directory(first.id)
        dir.resolve("account.v1").writeText("opaque")
        dir.resolve("pending-1.tmp").writeText("incomplete")
        dir.resolve("bad.pocketoscx").writeText("incomplete")
        val fresh = ExtensionFiles(temp.root).scan().single()
        assertEquals(disabled.revision, fresh.revision)
        assertFalse(dir.resolve("pending-1.tmp").exists())
        assertFalse(dir.resolve("bad.pocketoscx").exists())
        val updated = files.install(read(descriptor("1.1.0")), null, "0.6.8")
        assertEquals(first.instance, updated.instance)
        assertFalse(updated.enabled)
        assertEquals("opaque", dir.resolve("account.v1").readText())
        assertNotEquals(fresh.revision, updated.revision)
        assertThrows(IllegalArgumentException::class.java) { files.refresh(fresh) }
        assertThrows(IllegalArgumentException::class.java) { files.unpublish(disabled) }
        assertThrows(IllegalArgumentException::class.java) { files.install(first.info, null, "0.6.8") }
        assertThrows(IllegalArgumentException::class.java) {
            files.install(read(descriptor("1.2.0")), "https://example.org/index.json", "0.6.8")
        }
        assertEquals(updated.revision, files.read(first.id).revision)
        assertEquals(1, dir.listFiles()!!.count { it.extension == "pocketoscx" })
        val trash = files.unpublish(updated)
        assertTrue(files.scan().isEmpty())
        assertEquals(updated.id to trash, files.removals().single())
        assertTrue(trash.resolve("account.v1").exists())
        assertFalse(files.mayHaveAccount(first.id, trash))
        trash.resolve("active.json").delete()
        assertTrue(files.mayHaveAccount(first.id, trash))
    }

    @Test fun corruptionDoesNotCauseDataLossOrExposeAnUnverifiedExtension() {
        val files = ExtensionFiles(temp.root)
        val first = files.install(read(descriptor()), null, "0.6.8")
        val dir = files.directory(first.id)
        dir.resolve(first.identity.sha256 + ".pocketoscx").appendText(" ")
        val other = files.directory("org.example.incomplete").apply { mkdir() }
        assertTrue(files.scan().isEmpty())
        assertFalse(other.exists())
        assertTrue(dir.exists())
        assertThrows(IllegalArgumentException::class.java) { files.directory("../escape") }
    }
}
