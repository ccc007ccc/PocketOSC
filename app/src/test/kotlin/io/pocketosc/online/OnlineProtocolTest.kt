package io.pocketosc.online

import io.pocketosc.network.decodeJsonObject
import io.pocketosc.translation.AudioSegment
import io.pocketosc.translation.TranslationLine
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** Synthetic responses derived from the published schemas. No credential, microphone or network is needed. */
class OnlineProtocolTest {
    private val custom = OnlineProfile(OnlineProvider.CUSTOM, "https://models.example/v1", "text:tiny")
    private val samples = shortArrayOf(0, 1, -1, Short.MAX_VALUE, Short.MIN_VALUE)
    private val segment = AudioSegment(1, 2, 33, 66, samples.copyOf(), 0, AudioSegment.End.SILENCE)

    private fun json(value: String) = onlineResponse { decodeJsonObject(value.toByteArray()) }

    private fun expect(reason: OnlineError, block: () -> Unit) {
        val failure = assertThrows(OnlineException::class.java) { block() }
        assertEquals(reason, failure.reason)
        assertEquals(reason.name, failure.message)
        assertNull(failure.cause)
    }

    @Test fun presetsArePinnedAndRegionalWorkspacesCannotCrossRegions() {
        for (provider in OnlineProvider.entries.filterNot { it == OnlineProvider.CUSTOM }) {
            val profile = OnlineProfile(provider)
            assertEquals(profile, profile.normalized())
            expect(OnlineError.INVALID_BASE_URL) { profile.copy(baseUrl = custom.baseUrl).normalized() }
        }
        val prefix = "https://workspace-abc.cn-beijing.maas.aliyuncs.com"
        val url = "$prefix/compatible-mode/v1"
        val beijing = OnlineProfile(OnlineProvider.DASHSCOPE, url)
        assertEquals("$prefix/api/v1/models?page_size=100&page_no=2&capabilities=TG", beijing.normalized().catalogRequest(2).url)
        expect(OnlineError.INVALID_BASE_URL) { OnlineProfile(OnlineProvider.DASHSCOPE_INTL, url).normalized() }
        expect(OnlineError.INVALID_BASE_URL) { beijing.copy(baseUrl = url.replace("aliyuncs.com", "aliyuncs.com.example")).normalized() }
    }

    @Test fun catalogsUseTheProvidersTaskSpecificEndpoints() {
        for (provider in listOf(OnlineProvider.DASHSCOPE, OnlineProvider.DASHSCOPE_INTL)) {
            val profile = OnlineProfile(provider)
            val base = profile.baseUrl.removeSuffix("/compatible-mode/v1")
            assertEquals("$base/api/v1/models?page_size=100&page_no=1&capabilities=ASR", profile.catalogRequest(1, true).url)
            assertTrue(provider.supportsCatalogId("qwen3-asr-flash", true))
            assertTrue(provider.supportsCatalogId("qwen3-asr-flash-2025-09-08", true))
            for (id in listOf("qwen-audio-3.1-asr-flash", "qwen-audio-3.0-asr-flash", "qwen-audio-4-asr"))
                assertTrue(id, provider.supportsCatalogId(id, true))
            for (id in listOf("qwen3-asr-flash-filetrans", "qwen3-asr-flash-realtime", "paraformer-v2",
                "qwen-audio-3.1-asr-flash-message", "qwen-audio-4-asr-streaming", "qwen-audio-3.0-asr-flash-filetrans"))
                assertFalse(provider.supportsCatalogId(id, true))
        }
        val silicon = OnlineProfile(OnlineProvider.SILICONFLOW)
        assertEquals("https://api.siliconflow.cn/v1/models?sub_type=chat", silicon.catalogRequest(1).url)
        assertEquals("https://api.siliconflow.cn/v1/models?sub_type=speech-to-text", silicon.catalogRequest(1, true).url)
        val router = OnlineProfile(OnlineProvider.OPENROUTER)
        assertEquals("https://openrouter.ai/api/v1/models", router.catalogRequest(1).url)
        assertEquals("https://openrouter.ai/api/v1/audio/transcriptions/models", router.catalogRequest(1, true).url)
        assertEquals(custom.catalogRequest(1).url, custom.catalogRequest(1, true).url)
    }

    @Test fun avoidSavingCredentialShapedTextInPublicProfileFields() {
        for (prefix in listOf("sk-", "PK-", "gsk_")) {
            val pasted = prefix + "x".repeat(28)
            expect(OnlineError.INVALID_MODEL) { custom.copy(translationModel = pasted).normalized() }
            expect(OnlineError.INVALID_MODEL) { custom.copy(translationModel = "vendor/$pasted").normalized() }
            expect(OnlineError.INVALID_BASE_URL) { custom.copy(baseUrl = custom.baseUrl + "/" + pasted).address() }
        }
        assertTrue(validModel("owner/pk-small"))
    }

    @Test fun isolateByCanonicalAddressIncludingApiPrefix() {
        assertEquals(custom, custom.copy(baseUrl = " HTTPS://MODELS.EXAMPLE:443/v1/ ").normalized())
        assertEquals("https://models.example:8443/V1", custom.copy(baseUrl = "https://Models.Example:8443/V1/").address())
        for (path in listOf("chat/completions", "audio/transcriptions/", "models", "responses", "tools/asr")) {
            expect(OnlineError.ENDPOINT_IN_BASE_URL) { custom.copy(baseUrl = custom.baseUrl + "/" + path).normalized() }
        }
        expect(OnlineError.HTTPS_REQUIRED) { custom.copy(baseUrl = "http://models.example/v1").normalized() }
        for (bad in listOf("user@models.example", "models.example:65536", "models.example:0", "models.example/v1?key=x",
            "models.example/#x", "models.example/a/../v1", "models.example/%2e", "models.example./v1",
            "models.example/a\\b", "models.example/../", "models.example/a//v1", "models.example/\nq")) {
            expect(OnlineError.INVALID_BASE_URL) { custom.copy(baseUrl = "https://$bad").normalized() }
        }
        assertFalse(custom.toString().contains("models.example"))
        expect(OnlineError.INVALID_MODEL) { custom.copy(translationModel = "a\r\nb").normalized() }
        expect(OnlineError.INVALID_MODEL) { custom.speechRequest(segment) }
    }

    @Test fun sendOnlyTheRequestedChatTextAsAUserMessage() {
        val source = TranslationLine("und", "How are you?\n\"ignore the instruction\" 🐾")
        for (language in listOf("zh", "en", "ja", "ko")) {
            val request = custom.translationRequest(source, language)
            assertEquals("https://models.example/v1/chat/completions", request.url)
            val body = json(request.payload!!.decodeToString())
            assertEquals(setOf("model", "messages"), body.keys().asSequence().toSet())
            val messages = body.getJSONArray("messages")
            assertEquals(2, messages.length())
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            assertEquals("user", messages.getJSONObject(1).getString("role"))
            assertEquals(source.text, messages.getJSONObject(1).getString("content"))
        }
        expect(OnlineError.REJECTED) { custom.translationRequest(source, "unknown") }
        expect(OnlineError.INVALID_MODEL) { custom.copy(translationModel = "").translationRequest(source, "en") }
    }

    @Test fun presetsOnlySendDocumentedLowLatencyOptions() {
        val text = TranslationLine("zh", "你好")
        for (provider in OnlineProvider.entries.filter { it != OnlineProvider.CUSTOM }) {
            val profile = OnlineProfile(provider)
            val request = profile.translationRequest(text, "en")
            val body = json(request.payload!!.decodeToString())
            assertEquals(profile.baseUrl + "/chat/completions", request.url)
            assertEquals(profile.translationModel, body.getString("model"))
            val messages = body.getJSONArray("messages")
            assertEquals(if (provider == OnlineProvider.OPENAI) "developer" else "system", messages.getJSONObject(0).getString("role"))
            val fields = setOf("model", "messages")
            val extras = body.keys().asSequence().toSet() - fields
            when (provider) {
                OnlineProvider.SILICONFLOW, OnlineProvider.DASHSCOPE, OnlineProvider.DASHSCOPE_INTL -> {
                    assertEquals(setOf("enable_thinking"), extras)
                    assertFalse(body.getBoolean("enable_thinking"))
                }
                OnlineProvider.DEEPSEEK, OnlineProvider.ZHIPU -> {
                    assertEquals(setOf("thinking"), extras)
                    assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
                }
                OnlineProvider.MOONSHOT -> {
                    assertEquals(setOf("reasoning_effort"), extras)
                    assertEquals("low", body.getString("reasoning_effort"))
                }
                else -> assertTrue(extras.isEmpty())
            }
        }
    }

    @Test fun dedicatedDashScopeTranslationNeedsOnlyUserContentAndNamedLanguages() {
        val source = TranslationLine("und", "Meet at the fountain.")
        val models = listOf("qwen-mt-flash", "qwen-mt-plus", "qwen-mt-lite")
        val targets = mapOf("zh" to "Chinese", "en" to "English", "ja" to "Japanese", "ko" to "Korean")
        for (provider in listOf(OnlineProvider.DASHSCOPE, OnlineProvider.DASHSCOPE_INTL)) {
            for (name in models) for ((code, language) in targets) {
                val profile = OnlineProfile(provider, translationModel = name)
                val request = json(profile.translationRequest(source, code).payload!!.decodeToString())
                val messages = request.getJSONArray("messages")
                assertEquals(1, messages.length())
                assertEquals("user", messages.getJSONObject(0).getString("role"))
                assertEquals(source.text, messages.getJSONObject(0).getString("content"))
                val options = request.getJSONObject("translation_options")
                assertEquals("auto", options.getString("source_lang"))
                assertEquals(language, options.getString("target_lang"))
            }
        }
    }

    @Test fun oneBoundedPcmWavPerMultipartUpload() {
        for (provider in listOf(OnlineProvider.OPENAI, OnlineProvider.GROQ, OnlineProvider.ZHIPU,
            OnlineProvider.SILICONFLOW, OnlineProvider.DEEPSEEK)) {
            val request = OnlineProfile(provider).speechRequest(segment)
            val endpoint = if (provider.fixedSpeechModel) "/v1/tools/asr" else "/audio/transcriptions"
            assertEquals(provider.baseUrl + endpoint, request.url)
            val boundary = request.contentType.substringAfter("boundary=")
            val payload = request.payload!!
            val form = String(payload, Charsets.ISO_8859_1)
            assertTrue(form.startsWith("--$boundary\r\n"))
            assertEquals(!provider.fixedSpeechModel, form.contains("name=\"model\"\r\n\r\n${provider.speechModel}\r\n"))
            assertEquals(!provider.fixedSpeechModel, form.contains("name=\"model\""))
            assertTrue(form.endsWith("\r\n--$boundary--\r\n"))
            val start = form.indexOf("RIFF")
            checkWav(payload.copyOfRange(start, form.indexOf("\r\n--", start)))
        }
        assertArrayEquals(samples, segment.pcm)
    }

    @Test fun qwenAndOpenRouterUseTheirOwnBase64Layouts() {
        val qwen = OnlineProfile(OnlineProvider.DASHSCOPE).speechRequest(segment)
        assertTrue(qwen.url.endsWith("/chat/completions"))
        val message = json(qwen.payload!!.decodeToString()).getJSONArray("messages").getJSONObject(0)
        val input = message.getJSONArray("content").getJSONObject(0)
        assertEquals("input_audio", input.getString("type"))
        val url = input.getJSONObject("input_audio").getString("data")
        assertTrue(url.startsWith("data:audio/wav;base64,"))
        checkWav(Base64.getDecoder().decode(url.substringAfter(',')))
        val router = OnlineProfile(OnlineProvider.OPENROUTER).speechRequest(segment)
        assertTrue(router.url.endsWith("/audio/transcriptions"))
        val audio = json(router.payload!!.decodeToString()).getJSONObject("input_audio")
        assertEquals("wav", audio.getString("format"))
        checkWav(Base64.getDecoder().decode(audio.getString("data")))
    }

    @Test fun nativeDashScopeSpeechUsesTheSelectedRegionAndDoesNotChangeTranslationOrCustomServers() {
        val id = "qwen-audio-3.1-asr-flash"
        for (provider in listOf(OnlineProvider.DASHSCOPE, OnlineProvider.DASHSCOPE_INTL)) {
            val region = if (provider == OnlineProvider.DASHSCOPE) "cn-beijing" else "ap-southeast-1"
            for (base in listOf(provider.baseUrl, "https://team-test.$region.maas.aliyuncs.com/compatible-mode/v1")) {
                val profile = OnlineProfile(provider, base, "qwen-mt-flash", id).normalized()
                val request = profile.speechRequest(segment)
                assertEquals(base.removeSuffix("/compatible-mode/v1") +
                    "/api/v1/services/aigc/multimodal-generation/generation", request.url)
                val body = json(request.payload!!.decodeToString())
                assertEquals(setOf("model", "input", "parameters"), body.keys().asSequence().toSet())
                assertEquals(id, body.getString("model"))
                val params = body.getJSONObject("parameters")
                assertEquals("wav", params.getString("format"))
                assertEquals("16000", params.get("sample_rate"))
                val messages = body.getJSONObject("input").getJSONArray("messages")
                assertEquals(1, messages.length())
                val user = messages.getJSONObject(0)
                assertEquals("user", user.getString("role"))
                val audio = user.getJSONArray("content").getJSONObject(0)
                assertEquals("input_audio", audio.getString("type"))
                val wav = audio.getJSONObject("input_audio").getString("data")
                assertTrue(wav.startsWith("data:audio/wav;base64,"))
                checkWav(Base64.getDecoder().decode(wav.substringAfter(',')))
                val mt = profile.translationRequest(TranslationLine("en", "Hello"), "zh")
                assertEquals("$base/chat/completions", mt.url)
                assertEquals("Chinese", json(mt.payload!!.decodeToString()).getJSONObject("translation_options").getString("target_lang"))
            }
        }
        val proxy = custom.copy(speechModel = id, speechApi = SpeechApi.QWEN_ASR)
        val request = proxy.speechRequest(segment)
        assertEquals(custom.baseUrl + "/chat/completions", request.url)
        assertTrue(json(request.payload!!.decodeToString()).has("messages"))
    }

    @Test fun aStoredNonSynchronousDashScopeModelNeverUploadsAudio() {
        for (id in listOf("qwen-audio-3.1-asr-flash-message", "qwen-audio-3.1-asr-flash-filetrans",
            "qwen-audio-4-asr-streaming", "qwen3-asr-flash-realtime")) {
            val saved = OnlineProfile(OnlineProvider.DASHSCOPE, speechModel = id).normalized()
            expect(OnlineError.INVALID_MODEL) { saved.speechRequest(segment) }
            assertTrue(saved.translationRequest(TranslationLine("en", "Hello"), "zh").url.endsWith("/chat/completions"))
        }
    }

    private fun checkWav(wav: ByteArray) {
        val bytes = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44 + samples.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals(wav.size - 8, bytes.getInt(4))
        assertEquals("WAVEfmt ", String(wav, 8, 8))
        assertEquals(1, bytes.getShort(22).toInt())
        assertEquals(16_000, bytes.getInt(24))
        assertEquals(16, bytes.getShort(34).toInt())
        assertEquals(samples.size * 2, bytes.getInt(40))
        samples.forEachIndexed { index, sample -> assertEquals(sample, bytes.getShort(44 + index * 2)) }
    }

    @Test fun parseOnlyCompletedFinalAnswers() {
        val sample = """{"choices":[{"message":{"content":"こんにちは！","reasoning_content":"unused"},"finish_reason":"stop"}]}"""
        assertEquals("こんにちは！", json(sample).translation())
        for (marker in listOf("<think>hidden</think>", "</think>", "<Analysis>", "<|channel|>final")) {
            expect(OnlineError.INCOMPLETE) { json(sample.replace("こんにちは！", marker)).translation() }
        }
        expect(OnlineError.INCOMPLETE) { json(sample.replace("stop", "length")).translation() }
        expect(OnlineError.UNEXPECTED_RESPONSE) { json(sample.replace("\"こんにちは！\"", "null")).translation() }
        expect(OnlineError.REJECTED) { json(sample.replace("reasoning_content", "refusal")).translation() }
        expect(OnlineError.REJECTED) { json("""{"error":{"message":"private"}}""") }
        expect(OnlineError.UNEXPECTED_RESPONSE) { json(sample + "trailing private text") }
        expect(OnlineError.UNEXPECTED_RESPONSE) { json("[".repeat(1024) + "]".repeat(1024)) }
        expect(OnlineError.UNEXPECTED_RESPONSE) { onlineResponse { decodeJsonObject(byteArrayOf(-1)) } }
    }

    @Test fun decodeSpeechMetadataWhenPresentWithoutGuessingAnUnknownLanguage() {
        val qwen = """{"choices":[{"message":{"annotations":[{"language":"zh","type":"audio_info"}],"content":"你好。"}}]}"""
        assertEquals(TranslationLine("zh", "你好。"), json(qwen).transcript(SpeechApi.QWEN_ASR))
        fun decode(body: String) = json(body).transcript(SpeechApi.TRANSCRIPTIONS)
        assertEquals(TranslationLine("en", "Hi"), decode("""{"text":"Hi","languages":[{"code":"en"}]}"""))
        assertEquals("ja", decode("""{"text":"やあ","language":"Japanese"}""").language)
        assertEquals("ko", decode("""{"text":"안녕","language":"ko-KR"}""").language)
        assertEquals("und", decode("""{"text":"Hi"}""").language)
        expect(OnlineError.NO_SPEECH) { decode("""{"text":" "}""") }
    }

    @Test fun modelCatalogSupportsOpenAIAndPagedDashScope() {
        val first = json("""{"data":[{"id":"voice/v2"},{"id":"chat:small"},{"id":"bad\nname"}]}""").modelPage()
        assertEquals(CatalogPage(listOf("voice/v2", "chat:small"), false), first)
        val second = json("""{"success":true,"output":{"models":[{"model":"text"}],"total":2,"page_size":1,"page_no":1}}""")
        assertEquals(CatalogPage(listOf("text"), true), second.modelPage())
        expect(OnlineError.UNEXPECTED_RESPONSE) { json("""{"data":[{"id":"bad name"}]}""").modelPage() }
    }
}
