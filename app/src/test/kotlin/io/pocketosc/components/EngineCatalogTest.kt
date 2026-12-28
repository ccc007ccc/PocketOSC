package io.pocketosc.components

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** All compressed blocks, replies and paths in this suite are synthetic. */
class EngineCatalogTest {
    @get:Rule val temp = TemporaryFolder()
    private val names = buildMap {
        put("gguf", "libpocketosc_mt.so")
        put("qnn-asr", "libpocketosc_qnn_asr.so")
        for (v in listOf(73, 75, 79, 81, 85)) put("gguf-htp-v$v", "libggml-htp-v$v.so")
    }
    private fun ByteArray.sha() = MessageDigest.getInstance("SHA-256").digest(this).hex()
    private fun contents(name: String) = name.repeat(2048).toByteArray()
    private val out = ByteArrayOutputStream()
    private val lines = names.map { (id, name) ->
        out.write(name.toByteArray())
        val offset = out.size()
        val data = contents(name)
        val deflater = Deflater(9, true)
        try { DeflaterOutputStream(out, deflater).use { it.write(data) } } finally { deflater.end() }
        val compressed = out.toByteArray().copyOfRange(offset, out.size())
        listOf(id, "1.0.0", name, data.size, data.sha(), offset, compressed.size, compressed.sha()).joinToString("\t")
    }
    private val raw = out.apply { write(0) }.toByteArray()
    private val name = "PocketOSC-engine-${raw.sha().take(12)}-arm64.zip"
    private val header = listOf("PocketOSC-engines-v1", "arm64-v8a", raw.sha(), raw.size, name)
    private fun index(url: String = "-", rows: List<String> = lines) =
        ((header + url).joinToString("\t") + "\n" + rows.joinToString("\n") + "\n")
    private fun engines(arch: Int? = 79, value: String = index()) = EngineCatalog.read(value, arch, qnn = true, hexagon = true)
    private fun archive() = engines().first().files.first().engine!!

    @Test fun exactVersionsAndSocOnly() {
        assertEquals(listOf("libpocketosc_mt.so"), engines(null).first().files.map { it.name })
        for (v in listOf(73, 75, 79, 81, 85)) {
            val runtime = engines(v).first()
            val dsp = "libggml-htp-v$v.so"
            assertEquals(listOf("libpocketosc_mt.so", dsp), runtime.files.map { it.name })
            assertEquals(setOf(dsp), runtime.deferredLibraries)
            assertNotEquals(runtime.revision, engines(null).first().revision)
        }
        val minimal = EngineCatalog.read(index(rows = lines.take(1)), null, qnn = false, hexagon = false)
        assertEquals(listOf(GGUF_RUNTIME), minimal.map { it.id })
        assertThrows(IllegalArgumentException::class.java) { engines(value = index(rows = lines.dropLast(1))) }
        assertThrows(IllegalArgumentException::class.java) { engines(value = index(rows = lines.dropLast(1) + lines[1])) }
        assertThrows(IllegalArgumentException::class.java) { engines(value = index().replace("libpocketosc_mt.so", "../other.so")) }
        assertThrows(IllegalArgumentException::class.java) { engines(value = index().replace(name, "wrong.zip")) }
        assertThrows(IllegalArgumentException::class.java) { engines(value = index().replace("arm64-v8a", "x86")) }
        for (url in listOf("http://example.org/$name", "https://example.org/other.zip",
            "https://example.org/$name#file", "https://user@example.org/$name", "https://example.org/$name?file=unused"))
            assertThrows(IllegalArgumentException::class.java) { engines(value = index(url)) }
    }

    @Test fun malformedFilesAreRejectedBeforeQueueAdmission() {
        val archive = archive()
        for (invalid in listOf(raw.copyOf(raw.size - 1), raw + 0.toByte(), raw.clone().apply { this[30] = 0 })) {
            assertThrows(IOException::class.java) { runBlocking { EngineInput.read(archive, invalid.inputStream()) } }
        }
        assertThrows(IllegalArgumentException::class.java) { archive.copy(bytes = Long.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { archive.copy(bytes = 0) }
    }

    @Test fun importOnlySelectedLibrariesWithNoTrafficAndKeepInstalledWeights() = runBlocking {
        val legacy = temp.newFolder("weights")
        val data = contents("model")
        File(legacy, "voice.gguf").writeBytes(data)
        val model = Component("voice", "Voice", "v1", Kind.MODEL, listOf(
            Artifact("voice.gguf", data.size.toLong(), data.sha(), "https://example.org/model")), listOf("gguf"))
        val catalog = Catalog(engines() + model)
        val repository = ComponentRepository(catalog, temp.newFolder("components"), legacy, identity = null)
        val queue = ComponentQueue(repository, this, newTransfer = { error("Unexpected network access") })
        suspend fun waitFor(check: () -> Boolean) = withTimeout(5000) { while (!check()) delay(5) }
        waitFor { queue.states.values.none { it.phase == Phase.CHECKING } }
        val before = queue.states.getValue("voice")
        assertTrue(before.installed && !before.ready && before.canDownload)
        assertFalse(queue.download("voice"))
        assertFalse(queue.downloadAll(listOf("voice", "qnn-asr")))
        val estimate = repository.estimate(listOf("voice"), setOf("voice"))
        assertEquals(0L, estimate.download)
        assertEquals(catalog["gguf"].installedBytes, estimate.growth)
        val verified = EngineInput.read(archive(), raw.inputStream())
        assertTrue(queue.downloadAll(listOf("voice"), verified))
        waitFor { queue.states.getValue("voice").ready }
        assertFalse(queue.states.getValue("qnn-asr").installed)
        assertFalse(queue.remove("gguf"))
        repository.acquire("voice").use { files ->
            val runtime = files.directory("gguf")
            assertEquals(setOf("libpocketosc_mt.so", "libggml-htp-v79.so"), runtime.list()!!.toSet())
            runtime.listFiles()!!.forEach { assertArrayEquals(contents(it.name), it.readBytes()) }
            assertArrayEquals(data, File(files.directory("voice"), "voice.gguf").readBytes())
        }
        assertFalse(queue.download("qnn-asr"))
        assertTrue(queue.downloadAll(listOf("qnn-asr"), verified))
        waitFor { queue.states.getValue("qnn-asr").ready }
        assertTrue(queue.remove("qnn-asr"))
        waitFor { !queue.states.getValue("qnn-asr").installed }
        assertTrue(queue.states.getValue("voice").ready)
    }

    @Test fun httpsTransferReadsOnlyRequiredCompressedSlicesAndCanResume() = runBlocking {
        val url = "https://example.org/builds/$name"
        val gguf = engines(value = index(url)).first()
        val store = ComponentStore(temp.root, gguf, identity = null)
        val partial = File(store.installed.path + ".pending", gguf.files.first().name + ".part")
        partial.parentFile!!.mkdirs()
        val first = gguf.files.first().slice!!.offset.toInt()
        partial.writeBytes(raw.copyOfRange(first, first + 5))
        val ranges = mutableListOf<String>()
        var counter = 0
        val transfer = Transfer { source ->
            assertEquals(url, source)
            val slice = gguf.files[counter].slice!!
            val start = slice.offset.toInt() + if (counter++ == 0) 5 else 0
            val end = (slice.offset + slice.length).toInt()
            val range = "$start-${end - 1}"
            object : ComponentStoreTest.Reply(raw.copyOfRange(start, end), 206, "bytes $range/${raw.size}") {
                override fun getResponseCode(): Int {
                    val requested = getRequestProperty("Range")
                    assertEquals("bytes=$range", requested)
                    ranges += requested
                    return super.getResponseCode()
                }
            }
        }
        assertEquals(gguf.transferBytes - 5, store.cost().download)
        assertTrue(store.install(transfer) { _, _ -> }.ready)
        assertEquals(2, ranges.size)
        assertTrue(store.verified(forLoad = true))
    }
}
