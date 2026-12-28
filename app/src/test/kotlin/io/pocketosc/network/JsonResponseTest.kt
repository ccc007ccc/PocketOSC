package io.pocketosc.network

import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class JsonResponseTest {
    private class Response(val data: ByteArray, val declared: Long = -1) :
        HttpURLConnection(URL("https://example.invalid")) {
        var opened = false
        var closed = false
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getContentLengthLong() = declared
        override fun getInputStream() = object : ByteArrayInputStream(data) {
            init { opened = true }
            override fun close() { closed = true }
        }
    }

    @Test fun checksSizeBeforeOpeningWhileStreamingAndAfterEnd() {
        val bytes = """{"text":"字幕"}""".toByteArray()
        val limit = bytes.size
        val large = Response(bytes, Long.MAX_VALUE)
        assertThrows(InvalidJsonResponse::class.java) { large.readJsonResponse(limit) {} }
        assertFalse(large.opened)
        val chunked = Response(bytes)
        assertThrows(InvalidJsonResponse::class.java) { chunked.readJsonResponse(limit - 1) {} }
        assertTrue(chunked.closed)
        val truncated = Response(bytes, limit + 1L)
        val error = assertThrows(InvalidJsonResponse::class.java) { truncated.readJsonResponse(limit + 1) {} }
        assertTrue(error.incomplete)
        assertTrue(truncated.closed)
        assertEquals("字幕", Response(bytes).readJsonResponse(limit) {}.getString("text"))
    }

    @Test fun cancellationClosesTheStreamAndDoesNotBecomeAFormatError() {
        val response = Response(ByteArray(16384))
        var checks = 0
        assertThrows(CancellationException::class.java) {
            response.readJsonResponse(16384) { if (++checks == 3) throw CancellationException() }
        }
        assertTrue(response.closed)
    }

    @Test fun malformedBodyIsNeverIncludedInExceptions() {
        for (text in listOf("""{"text":"private"}{}""", """{"text":"private}""", """{'text':'private'}""")) {
            val failure = assertThrows(InvalidJsonResponse::class.java) {
                Response(text.toByteArray()).readJsonResponse(4096) {}
            }
            assertNull(failure.cause)
            assertNull(failure.message)
        }
    }
}
