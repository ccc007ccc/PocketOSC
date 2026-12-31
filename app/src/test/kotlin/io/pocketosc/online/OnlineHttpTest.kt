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
    private val qwen = OnlineProfile(OnlineProvider.DASHSCOPE, translationModel = "qwen-mt-flash",
        speechModel = "qwen-audio-3.1-asr-flash")
    private val clip = AudioSegment(1, 1, 0, 240, ShortArray(3840) { 1300 }, 0, AudioSegment.End.SILENCE)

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

    @Test fun retryRebuildsTheSameTranslationAndRechecksTheOriginalGrant() = runBlocking {
        val seen = mutableListOf<Fixture>()
        val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { url ->
            val status = if (seen.size == 1) 200 else 503
            Fixture(url, """{"choices":[{"message":{"content":"Hello"}}]}""", status).also { seen += it }
        })
        service.save(draft, sample)
        val adapter = service.translator(draft)
        val line = TranslationLine("zh", "你好")
        var alerts = 0
        val retry = OnlineRetry { alerts++ }
        assertEquals("Hello", retry.run { adapter.translate(line, "en") })
        assertEquals(2, seen.size)
        assertTrue(seen.all { it.posted.toString().contains(line.text) && it.closed.await(2, TimeUnit.SECONDS) })
        assertArrayEquals(seen.first().posted.toByteArray(), seen.last().posted.toByteArray())
        val waiting = CompletableDeferred<Unit>()
        val changing = launch { waiting.await(); service.deleteKey(draft.provider) }
        expect(OnlineError.KEY_REQUIRED) {
            retry.run(retrying = { waiting.complete(Unit) }) { adapter.translate(line, "en") }
        }
        changing.join()
        assertEquals(3, seen.size)
        assertEquals(2, alerts)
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
        assertEquals(listOf("text", "voice"), service.listModels(draft, sample)[false])
        assertFalse(service.hasKey(draft))
        val request = seen.single()
        assertEquals("https://test.example/v1/models", request.url.toString())
        assertEquals("GET", request.requestMethod)
        assertFalse(request.instanceFollowRedirects)
        assertFalse(request.useCaches)
        assertEquals("PocketOSC", request.getRequestProperty("User-Agent"))
        assertEquals(0, request.posted.size())
        assertTrue(request.getRequestProperty("Authorization") == "Bearer $sample")
        assertTrue(request.closed.await(2, TimeUnit.SECONDS))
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

    @Test fun emptyDraftMayBrowseButCannotBeSavedUntilItHasAUsableTask() = runBlocking {
        val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { Fixture(it, catalog) })
        val blank = draft.copy(translationModel = "", speechModel = "   ")
        assertEquals(listOf("text", "voice"), service.listModels(blank, sample)[false])
        for (profile in listOf(blank, blank.copy(speechApi = SpeechApi.NONE, speechModel = "unused"))) {
            expect(OnlineError.INVALID_MODEL) { service.save(profile, sample) }
        }
        assertFalse(service.hasKey(blank))
        val asrOnly = blank.copy(speechModel = "voice")
        service.save(asrOnly, sample)
        assertTrue(service.hasKey(asrOnly))
        val textOnly = draft.copy(speechModel = "")
        service.save(textOnly)
        assertEquals(textOnly, service.profile(textOnly.provider))
    }

    @Test fun existingAdaptersDoNotInheritAReplacementKeyOnTheSameAddress() = runBlocking {
        val calls = AtomicInteger()
        val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp {
            calls.incrementAndGet()
            Fixture(it, """{"choices":[{"message":{"content":"OK"}}]}""")
        })
        service.save(draft, sample)
        val oldText = service.translator(draft)
        val oldSpeech = service.recognizer(draft)
        val line = TranslationLine("en", "sample")
        val segment = AudioSegment(1, 1, 0, 20, ShortArray(320), 0, AudioSegment.End.SILENCE)
        service.save(draft, "synthetic-replacement-only")
        expect(OnlineError.KEY_REQUIRED) { oldText.translate(line, "zh") }
        expect(OnlineError.KEY_REQUIRED) { oldSpeech.recognize(segment) }
        assertEquals(0, calls.get())
        assertEquals("OK", service.translator(draft).translate(line, "zh"))
        assertEquals(1, calls.get())
    }

    @Test fun oneTaskLookupDoesNotTriggerAnotherOrSendSpeech() = runBlocking {
        val seen = mutableListOf<Fixture>()
        val profile = OnlineProfile(OnlineProvider.DASHSCOPE)
        val response = """{"success":true,"output":{"models":[{"model":"qwen3-asr-flash"},
            {"model":"qwen3-asr-flash-filetrans"},{"model":"qwen3-asr-flash-realtime"}],"total":3}}"""
        val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { Fixture(it, response).also { entry -> seen += entry } })
        assertEquals(mapOf(true to listOf("qwen3-asr-flash")), service.listModels(profile, sample, speech = true))
        val request = seen.single()
        assertEquals("GET", request.requestMethod)
        assertEquals("page_size=100&page_no=1&capabilities=ASR", request.url.query)
        assertEquals(0, request.posted.size())
        assertFalse(service.hasKey(profile))
    }

    @Test fun oneSharedGetPopulatesTwoDistinctPickersWithoutProbingModels() = runBlocking {
        for (provider in listOf(OnlineProvider.OPENAI, OnlineProvider.GROQ, OnlineProvider.ZHIPU)) {
            val seen = mutableListOf<Fixture>()
            val profile = OnlineProfile(provider)
            val response = """{"data":[{"id":"${profile.speechModel}"},{"id":"${profile.translationModel}"}]}"""
            val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { Fixture(it, response).also(seen::add) })
            val models = service.listModels(profile, sample)
            assertEquals(listOf(profile.speechModel), models[true])
            assertEquals(listOf(profile.translationModel), models[false])
            assertEquals("GET", seen.single().requestMethod)
            assertEquals(0, seen.single().posted.size())
            expect(OnlineError.INVALID_MODEL) { service.save(profile.copy(speechModel = profile.translationModel), sample) }
            expect(OnlineError.INVALID_MODEL) { service.save(profile.copy(translationModel = profile.speechModel), sample) }
            assertFalse(service.hasKey(profile))
            assertEquals(1, seen.size)
        }
    }

    @Test fun openRouterLatestAliasesSurviveListingSavingAndTranslation() = runBlocking {
        val id = "~deepseek/deepseek-flash-latest:tee"
        val profile = OnlineProfile(OnlineProvider.OPENROUTER, translationModel = id)
        val models = """{"data":[{"id":"$id"},{"id":"~openai/gpt-sol-latest"},{"id":"~vendor/bad:batch"},{"id":"~sk-invalid/model"}]}"""
        val seen = mutableListOf<Fixture>()
        val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp {
            val response = if (it.path.endsWith("/models")) models else """{"choices":[{"message":{"content":"Hello"}}]}"""
            Fixture(it, response).also(seen::add)
        })
        assertEquals(listOf(id, "~openai/gpt-sol-latest"), service.listModels(profile, sample)[false])
        service.save(profile, sample)
        val restored = service.profile(profile.provider)
        assertEquals(profile, restored)
        assertEquals("Hello", service.translator(restored).translate(TranslationLine("zh", "你好"), "en"))
        assertEquals(2, seen.size)
        assertEquals(id, org.json.JSONObject(seen.last().posted.toString()).getString("model"))
        for (bad in listOf("~", "~~vendor/model", "~vendor/", "~/model", "~vendor/sk-invalid",
                "~sk-invalid/model", "~vendor/" + "x".repeat(185))) {
            expect(OnlineError.INVALID_MODEL) { service.save(profile.copy(translationModel = bad), sample) }
        }
        expect(OnlineError.INVALID_MODEL) { service.save(qwen.copy(translationModel = id), sample) }
        assertEquals(2, seen.size)
    }

    @Test fun nativeDashScopeReturnsOnlyTheCompleteTranscriptForTheSelectedModel() = runBlocking {
        var response = ""
        val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { Fixture(it, response) })
        for (id in listOf("qwen-audio-3.0-asr-flash", "qwen-audio-3.1-asr-flash", "qwen-audio-4-asr")) {
            val profile = qwen.copy(speechModel = id)
            service.save(profile, sample)
            val adapter = service.recognizer(profile)
            fun wrap(fields: String) = if (id == "qwen-audio-4-asr") fields else """{"output":$fields}"""
            response = wrap("""{"text":"Hello. See you.","sentence":{"sentence_end":true,"text":"See you."}}""")
            assertEquals(TranslationLine("und", "Hello. See you."), adapter.recognize(clip))
            response = wrap("""{"text":"unsettled","sentence":{"sentence_end":false}}""")
            expect(OnlineError.INCOMPLETE) { adapter.recognize(clip) }
            response = wrap("""{"text":""}""")
            expect(OnlineError.NO_SPEECH) { adapter.recognize(clip) }
            response = wrap("""{"text":"$sample"}""")
            expect(OnlineError.UNEXPECTED_RESPONSE) { adapter.recognize(clip) }
            response = wrap("""{"text":"<think>private"}""")
            expect(OnlineError.INCOMPLETE) { adapter.recognize(clip) }
            response = """{"choices":[{"message":{"content":"wrong schema"}}]}"""
            expect(OnlineError.UNEXPECTED_RESPONSE) { adapter.recognize(clip) }
        }
    }

    @Test fun onlyDocumentedShortAudioRejectionsAreRecoverableAndOnlyForDashScopeSpeech() = runBlocking {
        var body = """{"code":"InvalidParameter","message":"The audio is empty"}"""
        var reads = 0
        val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { url ->
            object : Fixture(url, "", 400) {
                override fun getErrorStream(): InputStream {
                    reads++
                    return body.byteInputStream()
                }
            }
        })
        service.save(draft, sample)
        service.save(qwen, sample)
        expect(OnlineError.PARAMETERS) { service.translator(qwen).translate(TranslationLine("en", "Hello."), "zh") }
        expect(OnlineError.PARAMETERS) { service.recognizer(draft).recognize(clip) }
        assertEquals(0, reads)
        val adapter = service.recognizer(qwen)
        expect(OnlineError.NO_SPEECH) { adapter.recognize(clip) }
        val legacy = OnlineProfile(OnlineProvider.DASHSCOPE)
        service.save(legacy)
        val recognize = service.recognizer(legacy)
        body = """{"error":{"code":"InvalidFile.AudioLengthError","message":"Audio length must be between 1s and 300s."}}"""
        expect(OnlineError.NO_SPEECH) { recognize.recognize(clip) }
        assertEquals(2, reads)
        for (bad in listOf("""{"code":"InvalidParameter","message":"Bad model $sample"}""",
            """{"error":{"code":"InvalidParameter","message":"The audio is empty $sample"}}""",
            """{"code":"InputDataInspectionFailed","message":"The audio is empty"}""",
            """{"code":"InvalidFile.AudioLengthError"}""" + " ".repeat(16_384), "not JSON $sample")) {
            body = bad
            val error = expect(OnlineError.PARAMETERS) { recognize.recognize(clip) }
            assertEquals(400, error.httpStatus)
            assertFalse(error.notice().contains(sample))
        }
    }

    @Test fun onlyKnownSenseVoiceAnnotationsMayPrecedeAnOnlineTranscript() = runBlocking {
        var response = "<|zh|><|NEUTRAL|><|Speech|><|woitn|>你好。"
        val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp {
            Fixture(it, """{"text":"$response"}""")
        })
        val sense = OnlineProfile(OnlineProvider.SILICONFLOW)
        service.save(sense, sample)
        service.save(draft, sample)
        val recognizer = service.recognizer(sense)
        assertEquals("你好。", recognizer.recognize(clip).text)
        expect(OnlineError.INCOMPLETE) { service.recognizer(draft).recognize(clip) }
        response = "<|nospeech|><|EMO_UNKNOWN|><|Event_UNK|><|withitn|>"
        expect(OnlineError.NO_SPEECH) { recognizer.recognize(clip) }
        response = "<|en|><|Speech_Noise|><|Sing|><|GBG|>Good<|Breath|>morning."
        assertEquals("Good morning.", recognizer.recognize(clip).text)
        for (bad in listOf("<|zh|><|unknown|>bad", "<|en|><think>hidden</think>", "<|zh|><|channel|>analysis",
            "<|en|>hello<|im_end|>", "<|zh|><|endoftext|>hello", "bad<|startoftranscript|>")) {
            response = bad
            expect(OnlineError.INCOMPLETE) { recognizer.recognize(clip) }
        }
        response = "Good morning."
        assertEquals("Good morning.", recognizer.recognize(clip).text)
    }

    @Test fun providerErrorsNeverEscapeTheirProfileStatusOrCauseAnExtraCharge() = runBlocking {
        suspend fun check(provider: OnlineProvider, status: Int, problem: String, expected: OnlineError) {
            val profile = if (provider == OnlineProvider.CUSTOM) draft else OnlineProfile(provider)
            var requests = 0
            val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { url ->
                requests++
                object : Fixture(url, "", status) {
                    override fun getErrorStream() = problem.byteInputStream()
                }
            })
            service.save(profile, sample)
            val retry = OnlineRetry {}
            val source = TranslationLine("en", "Morning.")
            val failure = expect(expected) { retry.run { service.translator(profile).translate(source, "zh") } }
            assertEquals(status, failure.httpStatus)
            assertFalse(failure.notice().contains(sample))
            assertEquals(1, requests)
            if (profile.configuredFor(true)) {
                expect(expected) { retry.run { service.recognizer(profile).recognize(clip) } }
                assertEquals(2, requests)
            }
        }
        val sf = """{"code":20012,"message":"$sample"}"""
        for (provider in listOf(OnlineProvider.DASHSCOPE, OnlineProvider.DASHSCOPE_INTL)) {
            check(provider, 403, """{"error":{"code":"Arrearage"}}""", OnlineError.PAYMENT)
            check(provider, 403, """{"code":"Arrearage"}""", OnlineError.PAYMENT)
            check(provider, 403, """{"code":"AccessDenied"}""", OnlineError.AUTH)
            check(provider, 401, """{"code":"Arrearage"}""", OnlineError.AUTH)
        }
        check(OnlineProvider.SILICONFLOW, 400, sf, OnlineError.NOT_FOUND)
        check(OnlineProvider.CUSTOM, 400, sf, OnlineError.PARAMETERS)
        check(OnlineProvider.ZHIPU, 400, """{"error":{"code":"1211"}}""", OnlineError.NOT_FOUND)
        check(OnlineProvider.ZHIPU, 400, """{"error":{"code":"1210"}}""", OnlineError.PARAMETERS)
        check(OnlineProvider.ZHIPU, 429, """{"error":{"code":"1113"}}""", OnlineError.PAYMENT)
        check(OnlineProvider.ZHIPU, 429, """{"error":{"code":1113}}""", OnlineError.PAYMENT)
        check(OnlineProvider.ZHIPU, 429, """{"error":{"code":1320}}""", OnlineError.PAYMENT)
        check(OnlineProvider.ZHIPU, 400, """{"error":{"code":1222}}""", OnlineError.NOT_FOUND)
        check(OnlineProvider.ZHIPU, 400, """{"error":{"code":1301}}""", OnlineError.REJECTED)
        check(OnlineProvider.ZHIPU, 429, """{"error":{"code":1314}}""", OnlineError.AUTH)
        check(OnlineProvider.ZHIPU, 400, """{"error":{"code":1113}}""", OnlineError.PARAMETERS)
        check(OnlineProvider.ZHIPU, 429, """{"error":{"code":"1302"}}""", OnlineError.RATE_LIMIT)
        check(OnlineProvider.MOONSHOT, 429, """{"error":{"type":"exceeded_current_quota_error"}}""", OnlineError.PAYMENT)
        val limit = """{"error":{"code":"credit_balance_exhausted","message":"$sample"}}"""
        check(OnlineProvider.OPENAI, 429, limit, OnlineError.PAYMENT)
        check(OnlineProvider.OPENAI, 400, limit, OnlineError.PARAMETERS)
        check(OnlineProvider.OPENAI, 429, """{"error":{"code":"slow_down"}}""", OnlineError.RATE_LIMIT)
        check(OnlineProvider.OPENAI, 429, limit + " ".repeat(8_192), OnlineError.RATE_LIMIT)
        check(OnlineProvider.OPENROUTER, 403,
            """{"error":{"metadata":{"limit_source":"openrouter_key_limit"}}}""", OnlineError.PAYMENT)
        check(OnlineProvider.OPENROUTER, 403, """{"error":{"code":403}}""", OnlineError.AUTH)
        for (provider in listOf(OnlineProvider.DEEPSEEK, OnlineProvider.CUSTOM, OnlineProvider.GROQ)) {
            check(provider, 429, limit, OnlineError.RATE_LIMIT)
            check(provider, 400, """{"code":"InvalidFile.AudioLengthError"}""", OnlineError.PARAMETERS)
        }
    }

    @Test fun serverRetryRestrictionsCannotResubmitAPaidRequestDuringTheCaptionWindow() = runBlocking {
        for ((header, value) in listOf("x-should-retry" to " FaLsE ", "Retry-After" to "60",
            "Retry-After" to "9223372036854775807", "Retry-After" to "-1",
            "Retry-After" to "Wed, 21 Oct 2037 07:28:00 GMT")) {
            var calls = 0
            val service = OnlineModels(OnlineVaultTest.ephemeralVault(), OnlineHttp { url ->
                calls++
                object : Fixture(url, "", 503) {
                    override fun getHeaderField(name: String?) = value.takeIf { header.equals(name, true) }
                }
            })
            val profile = OnlineProfile(OnlineProvider.OPENAI)
            service.save(profile, sample)
            val failure = expect(OnlineError.SERVER) {
                OnlineRetry {}.run { service.recognizer(profile).recognize(clip) }
            }
            assertTrue(failure.temporary)
            assertEquals(1, calls)
        }
    }

    @Test fun slowDisconnectCannotTurnACompletedPostIntoAnotherCharge() = runBlocking {
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val fixture = object : Fixture(URL(draft.baseUrl), """{"text":"Hello."}""") {
            override fun disconnect() {
                release.await(4, TimeUnit.SECONDS)
                super.disconnect()
            }
        }
        val http = OnlineHttp(timeoutMs = 400) { calls.incrementAndGet(); fixture }
        try {
            val result = OnlineRetry {}.run(budgetMs = 2_500) { http.execute(draft.speechRequest(clip), auth) }
            assertEquals("Hello.", result.getString("text"))
            assertEquals(1, calls.get())
        } finally { release.countDown() }
        assertTrue(fixture.closed.await(2, TimeUnit.SECONDS))
    }

    @Test fun neverReplayAnAcceptedPostEvenIfReadingTheResultTimesOut() = runBlocking {
        for (socket in listOf(true, false)) {
            val calls = AtomicInteger()
            val http = OnlineHttp(timeoutMs = 400) { url ->
                calls.incrementAndGet()
                object : Fixture(url, "") {
                    override fun getInputStream(): InputStream {
                        if (!socket) closed.await(4, TimeUnit.SECONDS)
                        throw SocketTimeoutException(sample)
                    }
                }
            }
            val error = expect(OnlineError.TIMEOUT) {
                OnlineRetry {}.run(budgetMs = 2_500) { http.execute(draft.speechRequest(clip), auth) }
            }
            assertTrue(error.temporary)
            assertNull(error.retryAfterMs)
            assertEquals(1, calls.get())
        }
    }

    @Test fun aStalledDashScopeErrorBodyCannotTurnAKnownRejectionIntoARetry() = runBlocking {
        for (outerDeadline in listOf(false, true)) {
            val calls = AtomicInteger()
            val fixture = object : Fixture(URL(qwen.baseUrl), "", 400) {
                override fun getErrorStream(): InputStream {
                    closed.await(5, TimeUnit.SECONDS)
                    throw SocketTimeoutException(sample)
                }
            }
            val http = OnlineHttp(timeoutMs = if (outerDeadline) 5_000 else 500) {
                calls.incrementAndGet()
                fixture
            }
            val error = expect(OnlineError.PARAMETERS) {
                OnlineRetry {}.run(budgetMs = if (outerDeadline) 500 else 5_000) {
                    http.execute(qwen.speechRequest(clip), auth)
                }
            }
            assertEquals(400, error.httpStatus)
            assertTrue(fixture.closed.await(2, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
        }
    }

    @Test fun redirectionAndStatusErrorsCannotLeakAnErrorBodyOrCauseAnAutomaticRetry() = runBlocking {
        for ((status, reason) in mapOf(307 to OnlineError.REDIRECT, 400 to OnlineError.PARAMETERS,
            401 to OnlineError.AUTH, 402 to OnlineError.PAYMENT, 403 to OnlineError.AUTH, 404 to OnlineError.NOT_FOUND,
            409 to OnlineError.REJECTED, 413 to OnlineError.TOO_LARGE, 415 to OnlineError.PARAMETERS, 422 to OnlineError.PARAMETERS,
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
