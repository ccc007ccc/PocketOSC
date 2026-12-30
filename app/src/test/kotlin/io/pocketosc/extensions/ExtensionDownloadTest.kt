package io.pocketosc.extensions

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ExtensionDownloadTest {
    private val entry = indexedPackage(3)

    private open class Response(
        val status: Int = HTTP_OK,
        val location: String? = null,
        val length: Long = -1,
        val encoding: String? = null,
    ) : HttpURLConnection(URL("https://example.org")) {
        var disconnects = 0
        var opened = false
        var closed = false
        override fun connect() = Unit
        override fun disconnect() { disconnects++ }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String) = location.takeIf { name == "Location" }
        override fun getContentLengthLong() = length
        override fun getContentEncoding() = encoding
        override fun getInputStream(): InputStream = object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
            init { opened = true }
            override fun close() { closed = true }
        }
    }

    @Test fun followsOnlyExplicitHttpsRedirectsAndAcceptsSignedCdnLocations() = runBlocking {
        val destination = "https://cdn.example.org/file?temporary=abc%2F012&expires=1"
        val responses = listOf(Response(301, "next"), Response(302, "/latest"), Response(303, "/asset"),
            Response(307, "//mirror.example.org/file"), Response(308, destination), Response(length = 3))
        val requested = mutableListOf<URI>()
        val download = ExtensionDownload { target ->
            requested.add(target)
            responses[requested.lastIndex]
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), download.read(entry) { it.readBytes() })
        assertEquals("https://example.org/download/next", requested[1].toString())
        assertEquals("https://mirror.example.org/file", requested[4].toString())
        assertEquals(destination, requested.last().toString())
        for (response in responses) {
            assertEquals(1, response.disconnects)
            assertFalse(response.instanceFollowRedirects)
            assertFalse(response.useCaches)
            assertEquals("identity", response.getRequestProperty("Accept-Encoding"))
            assertEquals(response == responses.last(), response.closed)
        }
    }

    @Test fun rejectsMissingMalformedOrUnsafeLocationsBeforeTheNextRequest() {
        for (location in listOf(null, "", " ", "/bad path", "http://example.org/package",
            "https://user@host/asset", "https://host:65536/file", "#fragment", "file:///tmp/a")) {
            val response = Response(302, location)
            val download = ExtensionDownload { check(response.disconnects == 0); response }
            assertThrows(IOException::class.java) { runBlocking { download.read(entry) { fail() } } }
            assertEquals(1, response.disconnects)
            assertFalse(response.opened)
        }
    }

    @Test fun limitsLoopsAndNeverFetchesAnArchivedExtension() {
        val history = mutableListOf<Response>()
        val download = ExtensionDownload { Response(307, "/loop").also(history::add) }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { download.read(entry.copy(channel = ExtensionIndexChannel.ARCHIVED)) { fail() } }
        }
        assertTrue(history.isEmpty())
        assertThrows(IOException::class.java) { runBlocking { download.read(entry) { fail() } } }
        assertEquals(6, history.size)
        assertTrue(history.all { it.disconnects == 1 && !it.opened })
    }

    @Test fun rejectsPartialErrorsAndWrongHeadersBeforeReading() {
        for (reply in listOf(Response(206), Response(304), Response(503), Response(length = 0),
            Response(length = 4), Response(encoding = "gzip"), object : Response() {
                override fun getResponseCode(): Int = throw IOException()
            })) {
            assertThrows(IOException::class.java) { runBlocking { ExtensionDownload { reply }.read(entry) { fail() } } }
            assertFalse(reply.opened)
            assertEquals(1, reply.disconnects)
        }
    }

    @Test fun releasesConnectionWhenStagingRejectsChunkedResponse() {
        val reply = Response()
        assertThrows(ExtensionPackageException::class.java) {
            runBlocking { ExtensionDownload { reply }.read<Unit>(entry) { throw ExtensionPackageException("Invalid") } }
        }
        assertTrue(reply.closed)
        assertEquals(1, reply.disconnects)
    }

    @Test fun cancellingABlockedReadDisconnectsTheActiveHopOnce() = runBlocking {
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val redirect = Response(302, "/second")
        val body = object : Response() {
            override fun getInputStream() = object : InputStream() {
                override fun read(): Int {
                    started.countDown()
                    check(stopped.await(5, TimeUnit.SECONDS))
                    throw IOException("Disconnected")
                }
                override fun close() { closed = true }
            }
            override fun disconnect() {
                super.disconnect()
                stopped.countDown()
            }
        }
        val download = ExtensionDownload { if (it.path == "/second") body else redirect }
        val job = launch(Dispatchers.IO) { download.read(entry) { it.read() } }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        withTimeout(2_000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertTrue(body.closed)
        assertEquals(1, redirect.disconnects)
        assertEquals(1, body.disconnects)
    }
}
