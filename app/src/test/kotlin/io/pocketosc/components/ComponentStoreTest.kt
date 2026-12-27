package io.pocketosc.components

import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.files

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class ComponentStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val data = ByteArray(125_000) { (it % 251).toByte() }
    private val digest = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private val file = Artifact("sample.task", data.size.toLong(), digest, "https://example.org/test")
    private val spec = Component("fixture", "Test", "1", Kind.MODEL, listOf(file))
    private val store get() = ComponentStore(temp.root, spec, identity = null)
    private val target get() = File(store.installed, file.name)
    private val part get() = File(store.installed.path + ".pending", file.name + ".part")
    private fun partial(data: ByteArray) { part.parentFile!!.mkdirs(); part.writeBytes(data) }
    private val all = Stored(file.bytes, true)
    private val empty = Stored(0, false)

    open class Reply(val body: ByteArray, val status: Int = 200, val range: String? = null,
                        val length: Long = body.size.toLong()) : HttpURLConnection(URL("https://example.org/")) {
        var closed = false
        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String) = if (name == "Content-Range") range else null
        override fun getContentLengthLong() = length
        override fun getInputStream(): java.io.InputStream = body.inputStream()
    }

    private fun transfer(response: Reply) = Transfer { response }
    private fun fetch(transfer: Transfer) = runBlocking { store.install(transfer) { _, _ -> } }

    @Test fun manifestOnlyContainsFiveDataFilesWithUniqueNames() {
        val files = PoseModels.values().flatMap { it.files }
        assertEquals(5, files.map { it.name }.toSet().size)
        assertEquals(103_106_123L, PoseModels.FIT1.files.sumOf { it.bytes })
        assertTrue(files.all { it.digest.matches(Regex("[a-f0-9]{64}")) && it.bytes > 0 &&
            it.url.startsWith("https://") && it.name.matches(Regex("[a-z0-9_-]+[.](task|onnx|tflite)")) })
    }

    @Test fun bytesAreOnlyPublishedAfterVerificationAndSurviveRestart() {
        val response = Reply(data)
        val download = transfer(response)
        val events = mutableListOf<Long>()
        runBlocking {
            store.install(download) { n, _ ->
                assertFalse(target.exists())
                events.add(n)
            }
        }
        assertTrue(response.closed)
        assertEquals(events.sorted(), events)
        assertEquals(0L, events.first())
        assertTrue(events.any { it in 1 until file.bytes })
        assertEquals(file.bytes, events.last())
        assertFalse(part.exists())
        assertArrayEquals(data, target.readBytes())
        val offline = Transfer { error("Unexpected network request") }
        assertEquals(all, store.inspect())
        fetch(offline)
        store.remove()
        assertEquals(empty, store.inspect())
    }

    @Test fun pausedTransferResumesFromExactByteEvenAfterProcessDeath() {
        val first = transfer(Reply(data))
        assertThrows(InterruptedIOException::class.java) {
            runBlocking { store.install(first) { n, _ -> if (n > 0) first.stop() } }
        }
        val n = part.length()
        assertTrue(n in 1 until file.bytes)
        assertFalse(target.exists())
        val reply = Reply(data.copyOfRange(n.toInt(), data.size), 206, "bytes $n-${file.bytes - 1}/${file.bytes}")
        val resumed = transfer(reply)
        assertEquals(Stored(n, false), store.inspect())
        fetch(resumed)
        assertEquals("bytes=$n-", reply.getRequestProperty("Range"))
        assertEquals("identity", reply.getRequestProperty("Accept-Encoding"))
        assertArrayEquals(data, target.readBytes())
    }

    @Test fun rangeIgnoredReplacesInsteadOfAppending() {
        partial(data.copyOf(100))
        fetch(transfer(Reply(data)))
        assertArrayEquals(data, target.readBytes())
    }

    @Test fun unexpectedRangeOrLengthPreservesValidPartial() {
        val previous = data.copyOf(12)
        partial(previous)
        for (reply in listOf(Reply(data, 206, "bytes 0-124999/125000"), Reply(previous), Reply(data, 503))) {
            assertThrows(DownloadError::class.java) { fetch(transfer(reply)) }
            assertArrayEquals(previous, part.readBytes())
            assertFalse(target.exists())
            assertTrue(reply.closed)
        }
        assertThrows(DownloadError::class.java) { fetch(transfer(Reply(data, 416))) }
        assertFalse(part.exists())
    }

    @Test fun unknownLengthCannotInstallTruncatedOrOversizedData() {
        for (n in listOf(300, data.size + 1)) {
            part.delete()
            assertThrows(DownloadError::class.java) { fetch(transfer(Reply(data.copyOf(n), length = -1))) }
            assertTrue(part.length() in 1 until file.bytes)
            assertFalse(target.exists())
        }
    }

    @Test fun mismatchedHashIsDiscardedOnDownloadAndColdStart() {
        val invalid = data.clone().apply { this[0] = 100 }
        val bad = transfer(Reply(invalid))
        assertThrows(DownloadError::class.java) { fetch(bad) }
        assertFalse(part.exists())
        target.parentFile!!.mkdirs()
        target.writeBytes(invalid)
        assertEquals(empty, store.inspect())
        assertFalse(target.exists())
        partial(invalid)
        assertEquals(empty, store.inspect())
        partial(data)
        assertEquals(all, store.inspect())
        assertFalse(part.exists())
    }

    @Test fun remainingDirectoryAfterInterruptedRemovalCannotReportReady() {
        fetch(transfer(Reply(data)))
        assertTrue(store.stored().ready)
        assertTrue(target.delete())
        assertTrue(store.installed.isDirectory)
        assertFalse(store.stored().ready)
        assertEquals(empty, store.inspect())
    }

    @Test fun multiFileRetrySkipsVerifiedFilesAndClearsOnlyThisModel() {
        val other = temp.newFile("other.task")
        val second = file.copy(name = "second.onnx", url = file.url + "2")
        val files = listOf(file, second)
        val requests = mutableListOf<String>()
        val group = ComponentStore(temp.root, spec.copy(files = files), identity = null)
        val first = Transfer { url ->
            requests.add(url)
            Reply(data, if (url == file.url) 200 else 404)
        }
        assertThrows(DownloadError::class.java) { runBlocking { group.install(first) { _, _ -> } } }
        assertFalse(group.installed.exists())
        assertEquals(Stored(file.bytes, false), group.inspect())
        val retry = Transfer { url -> requests.add(url); Reply(data) }
        val progress = mutableListOf<Long>()
        runBlocking { group.install(retry) { n, _ -> progress.add(n) } }
        assertEquals(listOf(file.url, second.url, second.url), requests)
        assertEquals(file.bytes, progress.first())
        assertEquals(group.spec.transferBytes, progress.last())
        assertEquals(Stored(file.bytes * 2, true), group.inspect())
        partial(data.copyOf(4))
        group.remove()
        assertEquals(listOf(other), temp.root.listFiles()!!.toList())
    }

    @Test fun repairDownloadsOnlyDamagedPartsOfAModel() = runBlocking {
        val other = file.copy(name = "small.task", url = file.url + "/small")
        val group = ComponentStore(temp.root, spec.copy(files = listOf(file, other)), identity = null)
        group.install(Transfer { Reply(data) }) { _, _ -> }
        assertTrue(File(group.installed, other.name).delete())
        assertFalse(group.verified())
        assertEquals(Stored(file.bytes, false), group.inspect())
        assertEquals(InstallCost(other.bytes, other.bytes, other.bytes), group.cost())
        val repaired = group.install(Transfer { url -> assertEquals(other.url, url); Reply(data) }) { _, _ -> }
        assertTrue(repaired.ready && group.verified())
    }

    @Test fun directCostOnlyCountsMissingBytes() {
        partial(data.copyOf(512))
        val remaining = file.bytes - 512
        assertEquals(InstallCost(remaining, remaining, remaining), store.cost())
    }
}
