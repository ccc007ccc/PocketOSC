package io.pocketosc.online

import io.pocketosc.translation.AudioSegment
import io.pocketosc.translation.TranslationLine
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException

class OnlineHttpTest {
    /** No DNS, socket or credentials are used. This fake just implements the URLConnection contract. */
    private open class Fixture(
        url: URL, private val response: String, private val status: Int = 200,
    ) : HttpsURLConnection(url) {
        val posted = ByteArrayOutputStream()
        val closed = CountDownLatch(1)
        var read = false
        override fun connect() = Unit
        override fun disconnect() = closed.countDown()
        override fun usingProxy() = false
        override fun getCipherSuite() = "synthetic"
        override fun getServerCertificates() = emptyArray<Certificate>()
        override fun getLocalCertificates() = emptyArray<Certificate>()
        override fun getResponseCode() = status
        override fun getContentLengthLong() = -1L
        override fun getOutputStream() = posted
        override fun getInputStream(): InputStream {
            read = true
            return ByteArrayInputStream(response.toByteArray())
        }
    }

    private val draft = OnlineProfile(OnlineProvider.CUSTOM, "https://test.example/v1", "text", "voice", SpeechApi.TRANSCRIPTIONS)
    private val sample = "synthetic-fixture-only"
    private val auth = OnlineAuthorization(sample)
    private val catalog = """{"data":[{"id":"voice"},{"id":"text"},{"id":"text"}]}"""

    private suspend fun expect(reason: OnlineError, block: suspend () -> Unit): OnlineException {
        try {
            block()
        } catch (e: OnlineException) {
            assertNull(e.cause)
            assertEquals(reason.name, e.message)
            assertEquals(reason, e.reason)
            return e
        }
        throw AssertionError("Expected $reason")
    }

    @Test fun noImplicitRequestsAndNoSpeechTextOrProfileMutationDuringDiscovery() = runBlocking {
        val seen = mutableListOf<Fixture>()
        val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { url ->
            Fixture(url, catalog).also { seen += it }
        })
        val adapter = service.translator(draft)
        service.recognizer(draft)
        assertFalse(service.hasKey(draft))
        expect(OnlineError.KEY_REQUIRED) { adapter.translate(TranslationLine("und", "draft"), "en") }
        assertTrue(seen.isEmpty())
        assertEquals(listOf("text", "voice"), service.listModels(draft, sample))
        assertFalse(service.hasKey(draft))
        val request = seen.single()
        assertEquals("https://test.example/v1/models", request.url.toString())
        assertEquals("GET", request.requestMethod)
        assertFalse(request.instanceFollowRedirects)
        assertFalse(request.useCaches)
        assertEquals("PocketOSC", request.getRequestProperty("User-Agent"))
        assertEquals(0, request.posted.size())
        assertTrue(request.getRequestProperty("Authorization") == "Bearer $sample")
        assertEquals(0L, request.closed.count)
    }

    @Test fun presetsDoNotSendKeysOrDataToOtherOriginsOrAfterDeletion() = runBlocking {
        val seen = mutableListOf<Fixture>()
        val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { url ->
            val response = when (url.path) {
                "/v1/chat/completions" -> """{"choices":[{"message":{"content":"Hello"}}]}"""
                "/v1/audio/transcriptions" -> """{"text":"你好","language":"zh"}"""
                else -> error("Unexpected request")
            }
            Fixture(url, response).also { seen += it }
        })
        service.save(draft, sample)
        assertTrue(seen.isEmpty())
        val text = service.translator(draft)
        val audio = service.recognizer(draft)
        val segment = AudioSegment(1, 1, 0, 20, ShortArray(320), 0, AudioSegment.End.SILENCE)
        assertEquals("Hello", text.translate(TranslationLine("zh", "你好"), "en"))
        assertEquals(TranslationLine("zh", "你好"), audio.recognize(segment))
        assertTrue(seen.all { it.requestMethod == "POST" && !it.instanceFollowRedirects })
        assertFalse(seen.any { it.posted.toString().contains(sample) })
        assertTrue(seen.first().posted.toString().contains("你好"))
        assertFalse(seen.last().posted.toString().contains("你好"))
        expect(OnlineError.KEY_REQUIRED) { service.listModels(draft.copy(baseUrl = "https://next.example/v1")) }
        service.deleteKey(draft.provider)
        expect(OnlineError.KEY_REQUIRED) { audio.recognize(segment) }
        expect(OnlineError.KEY_REQUIRED) { text.translate(TranslationLine("zh", "你好"), "en") }
        assertEquals(2, seen.size)
    }

    @Test fun redirectionAndStatusErrorsCannotLeakAnErrorBodyOrCauseAnAutomaticRetry() = runBlocking {
        for ((status, reason) in mapOf(307 to OnlineError.REDIRECT, 400 to OnlineError.REJECTED,
            401 to OnlineError.AUTH, 403 to OnlineError.AUTH, 404 to OnlineError.NOT_FOUND,
            429 to OnlineError.RATE_LIMIT, 500 to OnlineError.SERVER, 504 to OnlineError.TIMEOUT)) {
            val seen = mutableListOf<Fixture>()
            val http = OnlineHttp { Fixture(it, """{"message":"$sample"}""", status).also { response -> seen += response } }
            val body = draft.translationRequest(TranslationLine("zh", "你好"), "en")
            val failure = expect(reason) { http.execute(body, auth) }
            assertEquals(status, failure.httpStatus)
            assertFalse(seen.single().read)
            assertFalse(seen.single().instanceFollowRedirects)
            assertTrue(body.payload!!.all { it.toInt() == 0 })
        }
    }

    @Test fun socketExceptionsMalformedRepliesAndReflectedCredentialsStayPrivate() = runBlocking {
        val source = TranslationLine("und", "write this")
        for ((error, reason) in listOf(SSLHandshakeException(sample) to OnlineError.TLS,
            SocketTimeoutException(sample) to OnlineError.TIMEOUT, IllegalArgumentException(sample) to OnlineError.NETWORK)) {
            expect(reason) { OnlineHttp { throw error }.execute(draft.catalogRequest(1), auth) }
        }
        for (body in listOf("not-json $sample", " ".repeat(131_073),
            """{"choices":[{"message":{"content":"from header $sample"}}]}""")) {
            val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { Fixture(it, body) })
            service.save(draft, sample)
            expect(OnlineError.UNEXPECTED_RESPONSE) { service.translator(draft).translate(source, "en") }
        }
    }

    @Test fun cancellingTheCallerOrReachingTheDeadlineDisconnectsBlockedReads() = runBlocking {
        for (cancel in listOf(true, false)) {
            val reading = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            val fixture = object : Fixture(URL(draft.baseUrl), catalog) {
                override fun getResponseCode(): Int {
                    reading.complete(Unit)
                    closed.await(5, TimeUnit.SECONDS)
                    return 200
                }
            }
            val http = OnlineHttp(timeoutMs = if (cancel) 5_000L else 500L) {
                calls.incrementAndGet()
                fixture
            }
            if (cancel) {
                val request = async { http.execute(draft.catalogRequest(1), auth) }
                withTimeout(2_000L) { reading.await() }
                request.cancelAndJoin()
                assertTrue(request.isCancelled)
            } else {
                expect(OnlineError.TIMEOUT) { http.execute(draft.catalogRequest(1), auth) }
            }
            assertTrue(fixture.closed.await(2, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
        }
    }
}
