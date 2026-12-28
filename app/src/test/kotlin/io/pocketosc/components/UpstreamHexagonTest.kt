package io.pocketosc.components

import io.pocketosc.components.ComponentStoreTest.Reply
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Random
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpstreamHexagonTest {
    @get:Rule val temp = TemporaryFolder()
    private val index get() = File("src/main/assets/hexagon.txt").readText()

    @Test fun eachArchitectureUsesOnlyTheTwoSharedLibrariesAndItsOwnProgram() {
        val catalog = index
        val variants = listOf(73, 75, 79, 81, 85).map { arch ->
            val component = UpstreamHexagon.read(catalog, arch)
            val names = listOf("libggml-base.so", "libggml-hexagon.so", "libggml-htp-v$arch.so")
            assertEquals(GGUF_HTP_RUNTIME, component.id)
            assertEquals(Kind.RUNTIME, component.kind)
            assertTrue(component.requires.isEmpty())
            assertEquals(names, component.files.map { it.name })
            assertEquals(names.toSet(), component.deferredLibraries)
            assertTrue(component.files.all { it.engine == null && it.slice!!.prefixBytes > 0 })
            component
        }
        assertEquals(1, variants.map { it.files.take(2) }.distinct().size)
        assertEquals(5, variants.map { it.revision }.distinct().size)
    }

    @Test fun hostedAdaptersAreIndependentOfTheUpstreamArchive() {
        val engines = EngineCatalog.read(File("engines/inference.txt").readText(), 79, qnn = true, hexagon = false)
        assertEquals(listOf(GGUF_RUNTIME, QNN_ASR_RUNTIME), engines.map { it.id })
        val adapters = engines.map { it.files.single() }
        assertEquals(listOf("libpocketosc_mt.so", "libpocketosc_qnn_asr.so"), adapters.map { it.name })
        val archive = adapters.map { it.engine }.distinct().single()!!
        assertTrue(archive.url!!.startsWith("https://"))
        assertNotEquals(archive.url, UpstreamHexagon.read(index, 79).files.first().url)
        for (adapter in adapters) {
            val range = adapter.slice!!
            assertEquals(0, range.prefixBytes)
            assertThrows(IllegalArgumentException::class.java) { adapter.copy(slice = range.copy(prefixBytes = 1)) }
        }
    }

    @Test fun malformedRowsAreRejectedEvenForUnselectedArchitectures() {
        val lines = index.trimEnd().lines()
        fun edited(row: Int, column: Int, value: String) = lines.toMutableList().apply {
            this[row] = this[row].split('\t').toMutableList().apply { this[column] = value }.joinToString("\t")
        }.joinToString("\n")
        val last = lines.lastIndex
        val invalid = listOf(lines.dropLast(1).joinToString("\n"), index + lines.last(),
            edited(0, 4, "https://example.org/a.tar.gz"), edited(0, 3, "0".repeat(63)),
            edited(last, 0, "libggml-htp-v73.so"), edited(last, 1, "0"), edited(last, 2, "x".repeat(64)),
            edited(last, 3, Long.MAX_VALUE.toString()), edited(last, 4, "8388609"), edited(last, 5, "bad"),
            edited(last, 6, "-1"), edited(last, 6, "0"), edited(last, 6, "4194305"))
        for (value in invalid) assertThrows(IllegalArgumentException::class.java) { UpstreamHexagon.read(value, 73) }
        assertThrows(IllegalArgumentException::class.java) { UpstreamHexagon.read(index, 80) }
    }

    private val payload = ByteArray(146_339).apply { Random(71).nextBytes(this) }
    private val prefix = ByteArray(131_195) { if (it < 65_536) 42 else 71 }
    private fun ByteArray.sha() = MessageDigest.getInstance("SHA-256").digest(this).hex()

    // A sync flush supplies an unfinished, byte-aligned block. The discarded history
    // can differ from the installer's dictionary, but the requested bytes must match.
    private fun deflate(raw: ByteArray, finish: Boolean = true, dictionary: Boolean = false): ByteArray {
        val encoder = Deflater(6, true)
        val out = ByteArrayOutputStream()
        try {
            if (dictionary) encoder.setDictionary(ByteArray(32 * 1024) { 42 })
            return DeflaterOutputStream(out, encoder, true).use {
                it.write(raw)
                if (finish) it.finish() else it.flush()
                out.toByteArray()
            }
        } finally { encoder.end() }
    }

    private fun fixture(body: ByteArray, skip: Int, packedHash: String = body.sha(),
                        fileHash: String = payload.sha()): ComponentStore {
        val slice = Slice(701L, body.size.toLong(), 901L + body.size, packedHash, skip)
        val file = Artifact("libTest.so", payload.size.toLong(), fileHash, "https://example.org/test", slice)
        return ComponentStore(temp.newFolder(), Component("test", "Test", "1", Kind.RUNTIME, listOf(file)), identity = null)
    }

    private fun install(store: ComponentStore, body: ByteArray, cancel: Boolean = false) = runBlocking {
        val slice = store.spec.files.single().slice!!
        val range = "${slice.offset}-${slice.offset + slice.length - 1}"
        val reply = Reply(body, 206, "bytes $range/${slice.archiveSize}")
        val transfer = Transfer { reply }
        store.install(transfer) { _, verifying -> if (cancel && verifying) transfer.stop() }
        assertEquals("bytes=$range", reply.getRequestProperty("Range"))
        assertArrayEquals(payload, File(store.installed, "libTest.so").readBytes())
    }

    private fun reject(body: ByteArray, skip: Int, packedHash: String = body.sha(), fileHash: String = payload.sha()) {
        val store = fixture(body, skip, packedHash, fileHash)
        assertThrows(DownloadError::class.java) { install(store, body) }
        assertFalse(store.installed.exists())
        assertEquals(Stored(0L, false), store.stored())
    }

    @Test fun plainDeflateRequiresOneCompleteStreamAndAnExactOutputSize() {
        val raw = deflate(payload)
        install(fixture(raw, 0), raw)
        reject(raw + byteArrayOf(1), 0)
        reject(deflate(payload, finish = false), 0)
        reject(deflate(payload + byteArrayOf(1)), 0)
    }

    @Test fun windowDiscardsMultipleBuffersOfHistoryAndStopsBeforeTheFollowingMember() {
        val body = deflate(prefix + payload + ByteArray(72_300), finish = false, dictionary = true)
        install(fixture(body, prefix.size), body)
        reject(body, prefix.size + 1)
        reject(body.copyOf(body.size / 2), prefix.size)
        reject(deflate(prefix), prefix.size)
        val bad = "0".repeat(64)
        reject(body, prefix.size, packedHash = bad)
        reject(body, prefix.size, fileHash = bad)
    }

    @Test fun cancellationBeforeVerificationRetainsOnlyTheCompressedRangeForRetry() {
        val body = deflate(prefix + payload, finish = false)
        val store = fixture(body, prefix.size)
        assertThrows(InterruptedIOException::class.java) { install(store, body, cancel = true) }
        assertFalse(store.installed.exists())
        assertEquals(Stored(body.size.toLong(), false), store.stored())
        assertEquals(Stored(body.size.toLong(), true, payload.size.toLong()), store.inspect())
        assertArrayEquals(payload, File(store.installed, "libTest.so").readBytes())
    }

    @Test fun acceleratorLeaseProtectsBothRootsButCpuDoesNotNeedTheExtension() {
        val bytes = byteArrayOf(7, 9)
        fun component(id: String, name: String, requires: List<String> = emptyList()) = Component(
            id, id, "1", if (requires.isEmpty()) Kind.RUNTIME else Kind.MODEL,
            listOf(Artifact(name, bytes.size.toLong(), bytes.sha(), "https://example.org/$name")), requires)
        val base = component(GGUF_RUNTIME, "libbase.so")
        val htp = component(GGUF_HTP_RUNTIME, "libhtp.so")
        val model = component("model", "small.gguf", listOf(base.id))
        val repository = ComponentRepository(Catalog(listOf(base, htp, model)), temp.root, identity = null)
        fun stage(item: Component) {
            val dir = repository[item.id].installed
            assertTrue(dir.mkdirs())
            File(dir, item.files.single().name).writeBytes(bytes)
        }
        stage(base)
        stage(model)
        assertThrows(IllegalStateException::class.java) { repository.acquire(model.id, htp.id) }
        repository.acquire(model.id).use { cpu ->
            assertEquals(listOf(base), cpu.runtimes)
            stage(htp)
            repository.acquire(model.id, htp.id).use { accelerated ->
                assertEquals(listOf(base, htp), accelerated.runtimes)
                for (id in listOf(base.id, model.id, htp.id)) assertFalse(repository.reserveRemoval(id))
            }
            assertTrue(repository.reserveRemoval(htp.id))
            assertFalse(repository.reserveRemoval(base.id))
            assertFalse(repository.reserveRemoval(model.id))
            repository.endRemoval(htp.id)
        }
        for (id in listOf(base.id, model.id, htp.id)) {
            assertTrue(repository.reserveRemoval(id))
            repository.endRemoval(id)
        }
    }
}
