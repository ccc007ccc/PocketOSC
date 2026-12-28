package io.pocketosc.components

import io.pocketosc.components.ComponentStoreTest.Reply
import io.pocketosc.pose.poseComponents
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

class RuntimeCatalogTest {
    @get:Rule val temp = TemporaryFolder()
    private fun asset(name: String) = File("src/main/assets", name).readBytes()
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private val raw = ByteArray(350_000).apply { java.util.Random(42).nextBytes(this) }
    private val packed = ByteArrayOutputStream().let { out ->
        val deflater = Deflater(6, true)
        try { DeflaterOutputStream(out, deflater).use { it.write(raw) } } finally { deflater.end() }
        out.toByteArray()
    }
    private val range = Slice(513L, packed.size.toLong(), packed.size + 850L, digest(packed))
    private val file = Artifact("libTest.so", raw.size.toLong(), digest(raw), "https://example.org/runtime.aar", range)
    private val spec = Component("runtime", "Sample", "1.0", Kind.RUNTIME, listOf(file))
    private val end = range.offset + range.length - 1
    private fun response(offset: Int = 0, body: ByteArray = packed.copyOfRange(offset, packed.size)) =
        Reply(body, 206, "bytes ${range.offset + offset}-$end/${range.archiveSize}")
    private fun install(store: ComponentStore, reply: Reply) = runBlocking {
        store.install(Transfer { reply }) { _, _ -> }
    }

    @Test fun releaseCatalogAndDependenciesArePinned() {
        val runtimes = RuntimeCatalog.read(::asset)
        val catalog = Catalog(runtimes + poseComponents())
        assertEquals(listOf("litert", "mediapipe", "pose-full"), catalog.plan("pose-full"))
        assertEquals(listOf("litert", "mediapipe", "pose-lite"), catalog.plan("pose-lite"))
        assertEquals(listOf("litert", "mediapipe", "onnx", "qnn", "pose-fit1"), catalog.plan("pose-fit1"))
        val original = runtimes.filterNot { it.id.startsWith("qnn-v") }
        assertEquals(12, original.flatMap { it.files }.map { it.name }.toSet().size)
        assertEquals(69_998_658L, original.sumOf { it.transferBytes })
        for (arch in listOf(75, 81, 85)) {
            val plugin = catalog["qnn-v$arch"]
            assertEquals(5, plugin.files.size)
            assertTrue(plugin.requires.isEmpty())
            assertTrue(plugin.files.any { it.name == "libQnnHtpV${arch}Stub.so" })
            assertEquals(setOf("libQnnHtpV${arch}Skel.so"), plugin.deferredLibraries)
        }
        assertEquals(setOf("libQnnHtpV79Skel.so", "libonnxruntime_providers_qnn.so"), catalog["qnn"].deferredLibraries)
        assertTrue(original.filter { it.id != "qnn" }.all { it.deferredLibraries.isEmpty() })
        assertTrue(runtimes.all { r -> r.files.all { it.slice != null && it.name.startsWith("lib") } })
    }

    @Test fun changedRangeOrSignatureFailsBeforeParsing() {
        for (name in listOf("runtimes.txt", "runtimes.sig", "runtimes.pub")) {
            assertThrows(Exception::class.java) {
                RuntimeCatalog.read { path -> asset(path).also { if (name == path) it[it.size/2] = 33 } }
            }
        }
    }

    @Test fun badPathsAndInvalidDependencyGraphsAreRejected() {
        for (name in listOf("", "..", "../other", "/lib.so", "lib/a", "a.part", "a.tmp")) {
            assertThrows(IllegalArgumentException::class.java) { file.copy(name = name) }
        }
        assertThrows(IllegalArgumentException::class.java) { file.copy(url = "http://example.org/file") }
        assertThrows(IllegalArgumentException::class.java) { range.copy(offset = Long.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { spec.copy(deferredLibraries = setOf("missing.so")) }
        assertThrows(IllegalArgumentException::class.java) { Catalog(listOf(spec, spec)) }
        assertThrows(IllegalArgumentException::class.java) { Catalog(listOf(spec.copy(requires = listOf("other")))) }
        assertThrows(IllegalArgumentException::class.java) { Catalog(listOf(spec.copy(requires = listOf("runtime")))) }
    }

    @Test fun verifiedSliceResumesAtArchiveOffsetAndInstallsOnlyExpectedFile() {
        val store = ComponentStore(temp.root, spec, identity = null)
        val partial = File(store.installed.path + ".pending", "libTest.so.part")
        partial.parentFile!!.mkdirs()
        partial.writeBytes(packed.copyOf(117))
        assertEquals(InstallCost(range.length - 117, file.bytes - 117,
            range.length - 117 + file.bytes), store.cost())
        val reply = response(117)
        install(store, reply)
        assertEquals("bytes=630-$end", reply.getRequestProperty("Range"))
        assertTrue(store.verified())
        assertFalse(partial.exists())
        assertEquals(Stored(range.length, true, raw.size.toLong()), store.inspect())
        assertArrayEquals(raw, File(store.installed, file.name).readBytes())
        File(store.installed, "unlisted.so").writeBytes(raw)
        assertFalse(store.verified())
    }

    @Test fun ignoredRangeTruncatedBodiesAndBothDigestMismatchesNeverPublish() {
        val store = ComponentStore(temp.root, spec, identity = null)
        for (reply in listOf(Reply(packed), response(1), response(body = packed.copyOf(120)),
            response(body = packed.clone().apply { this[2] = 12 }))) {
            assertThrows(DownloadError::class.java) { install(store, reply) }
            assertFalse(store.installed.exists())
            assertTrue(reply.closed)
        }
        for (bad in listOf(file.copy(digest = "0".repeat(64)), file.copy(bytes = raw.size - 1L))) {
            val wrong = ComponentStore(temp.root, spec.copy(files = listOf(bad)), identity = null)
            assertThrows(DownloadError::class.java) { install(wrong, response()) }
            assertFalse(wrong.installed.exists())
        }
    }

    @Test fun resumingVerificationCannotSilentlyTurnIntoANewVendorDownload() {
        val store = ComponentStore(temp.root, spec, identity = null)
        for (damaged in listOf(true, false)) {
            val body = packed.clone()
            if (damaged) body[0] = body[0].inc()
            val download = Transfer { response(body = body) }
            assertThrows(InterruptedIOException::class.java) {
                runBlocking { store.install(download) { _, verifying -> if (verifying) download.stop() } }
            }
            assertEquals(Stored(range.length, false), store.stored())
            assertEquals(0L, store.cost().download)
            val offline = Transfer { error("No network request was approved") }
            if (damaged) {
                val error = assertThrows(DownloadError::class.java) {
                    runBlocking { store.install(offline) { _, _ -> } }
                }
                assertFalse(error.retryable)
                assertEquals(Stored(0, false), store.stored())
                assertEquals(range.length, store.cost().download)
            } else {
                runBlocking { store.install(offline) { _, _ -> } }
                assertTrue(store.verified())
            }
        }
    }

    @Test fun failedNewRevisionRetainsTheVerifiedOldOneAndNeverMixesLibraries() {
        val old = ComponentStore(temp.root, spec, identity = null)
        install(old, response())
        val upgrade = ComponentStore(temp.root, spec.copy(version = "2.0"), identity = null)
        assertNotEquals(old.installed, upgrade.installed)
        assertThrows(DownloadError::class.java) { install(upgrade, Reply(raw, 503)) }
        assertFalse(upgrade.verified())
        assertTrue(ComponentStore(temp.root, spec, identity = null).verified())
        install(upgrade, response())
        assertTrue(upgrade.verified())
    }

    @Test fun migrationReusesExistingWeightsAndResumesTheNextOne() {
        val legacy = temp.newFolder("models")
        val a = file.copy(name = "a.task", slice = null)
        val b = a.copy(name = "b.task")
        File(legacy, a.name).writeBytes(raw)
        File(legacy, "b.task.part").writeBytes(raw.copyOf(222))
        val store = ComponentStore(temp.root, Component("pair", "Pair", "1", Kind.MODEL, listOf(a, b)), legacy, identity = null)
        assertEquals(Stored(raw.size + 222L, false), store.inspect())
        assertEquals(0, legacy.list()!!.size)
        val reply = Reply(raw.copyOfRange(222, raw.size), 206, "bytes 222-${raw.size-1}/${raw.size}")
        install(store, reply)
        assertEquals("bytes=222-", reply.getRequestProperty("Range"))
        assertTrue(store.verified())
    }
}
