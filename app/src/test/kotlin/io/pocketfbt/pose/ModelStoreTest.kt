package io.pocketfbt.pose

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

class ModelStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val data = ByteArray(125_000) { (it % 251).toByte() }
    private val digest = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private val file = ModelFile("sample.task", data.size.toLong(), digest, "https://example.org/test")
    private val target get() = File(temp.root, file.name)
    private val part get() = File(temp.root, file.name + ".part")
    private val all = Stored(file.bytes, true)
    private val empty = Stored(0, false)

    private class Reply(val body: ByteArray, val status: Int = 200, val range: String? = null,
                        val length: Long = body.size.toLong()) : HttpURLConnection(URL("https://example.org/")) {
        var closed = false
        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String) = if (name == "Content-Range") range else null
        override fun getContentLengthLong() = length
        override fun getInputStream() = body.inputStream()
    }

    private fun store(response: Reply) = ModelStore(temp.root, listOf(file)) { response }
    private fun fetch(store: ModelStore) = runBlocking { store.download { _, _ -> } }

    @Test fun manifestOnlyContainsFiveDataFilesWithUniqueNames() {
        val files = PoseModels.values().flatMap { it.files }
        assertEquals(5, files.map { it.name }.toSet().size)
        assertEquals(103_106_123L, PoseModels.FIT1.files.sumOf { it.bytes })
        assertTrue(files.all { it.sha256.matches(Regex("[a-f0-9]{64}")) && it.bytes > 0 &&
            it.url.startsWith("https://") && it.name.matches(Regex("[a-z0-9_-]+[.](task|onnx|tflite)")) })
    }

    @Test fun bytesAreOnlyPublishedAfterVerificationAndSurviveRestart() {
        val response = Reply(data)
        val store = store(response)
        val events = mutableListOf<Long>()
        runBlocking {
            store.download { n, _ ->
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
        val offline = ModelStore(temp.root, listOf(file)) { error("Unexpected network request") }
        assertEquals(all, offline.inspect())
        fetch(offline)
        offline.remove()
        assertEquals(empty, offline.inspect())
    }

    @Test fun pausedTransferResumesFromExactByteEvenAfterProcessDeath() {
        val first = store(Reply(data))
        assertThrows(InterruptedIOException::class.java) {
            runBlocking { first.download { n, _ -> if (n > 0) first.pause() } }
        }
        val n = part.length()
        assertTrue(n in 1 until file.bytes)
        assertFalse(target.exists())
        val reply = Reply(data.copyOfRange(n.toInt(), data.size), 206, "bytes $n-${file.bytes - 1}/${file.bytes}")
        val resumed = store(reply)
        assertEquals(Stored(n, false), resumed.inspect())
        fetch(resumed)
        assertEquals("bytes=$n-", reply.getRequestProperty("Range"))
        assertEquals("identity", reply.getRequestProperty("Accept-Encoding"))
        assertArrayEquals(data, target.readBytes())
    }

    @Test fun rangeIgnoredReplacesInsteadOfAppending() {
        part.writeBytes(data.copyOf(100))
        fetch(store(Reply(data)))
        assertArrayEquals(data, target.readBytes())
    }

    @Test fun unexpectedRangeOrLengthPreservesValidPartial() {
        val previous = data.copyOf(12)
        part.writeBytes(previous)
        for (reply in listOf(Reply(data, 206, "bytes 0-124999/125000"), Reply(previous), Reply(data, 503))) {
            assertThrows(DownloadError::class.java) { fetch(store(reply)) }
            assertArrayEquals(previous, part.readBytes())
            assertFalse(target.exists())
            assertTrue(reply.closed)
        }
        assertThrows(DownloadError::class.java) { fetch(store(Reply(data, 416))) }
        assertFalse(part.exists())
    }

    @Test fun unknownLengthCannotInstallTruncatedOrOversizedData() {
        for (n in listOf(300, data.size + 1)) {
            part.delete()
            assertThrows(DownloadError::class.java) { fetch(store(Reply(data.copyOf(n), length = -1))) }
            assertTrue(part.length() in 1 until file.bytes)
            assertFalse(target.exists())
        }
    }

    @Test fun mismatchedHashIsDiscardedOnDownloadAndColdStart() {
        val invalid = data.clone().apply { this[0] = 100 }
        val store = store(Reply(invalid))
        assertThrows(DownloadError::class.java) { fetch(store) }
        assertFalse(part.exists())
        target.writeBytes(invalid)
        assertEquals(empty, store.inspect())
        assertFalse(target.exists())
        part.writeBytes(invalid)
        assertEquals(empty, store.inspect())
        part.writeBytes(data)
        assertEquals(all, store.inspect())
        assertFalse(part.exists())
    }

    @Test fun multiFileRetrySkipsVerifiedFilesAndClearsOnlyThisModel() {
        val other = temp.newFile("other.task")
        val second = file.copy(name = "second.onnx", url = file.url + "2")
        val files = listOf(file, second)
        val requests = mutableListOf<String>()
        val first = ModelStore(temp.root, files) { url ->
            requests.add(url)
            Reply(data, if (url == file.url) 200 else 404)
        }
        assertThrows(DownloadError::class.java) { fetch(first) }
        assertEquals(Stored(file.bytes, false), first.inspect())
        val retry = ModelStore(temp.root, files) { url -> requests.add(url); Reply(data) }
        val progress = mutableListOf<Long>()
        runBlocking { retry.download { n, _ -> progress.add(n) } }
        assertEquals(listOf(file.url, second.url, second.url), requests)
        assertEquals(file.bytes, progress.first())
        assertEquals(retry.total, progress.last())
        assertEquals(Stored(file.bytes * 2, true), retry.inspect())
        part.writeBytes(data.copyOf(4))
        retry.remove()
        assertEquals(listOf(other), temp.root.listFiles()!!.toList())
    }
}
