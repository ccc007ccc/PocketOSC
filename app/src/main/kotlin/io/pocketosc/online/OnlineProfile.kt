package io.pocketosc.online

import java.io.IOException
import java.net.URI

internal enum class SpeechApi { NONE, TRANSCRIPTIONS, QWEN_ASR }

/** A preset pins both the host and API prefix. IDs remain editable as accounts and catalogs change. */
internal enum class OnlineProvider(
    val title: String,
    val baseUrl: String,
    val translationModel: String,
    val speechModel: String = "",
    val speechApi: SpeechApi = if (speechModel.isEmpty()) SpeechApi.NONE else SpeechApi.TRANSCRIPTIONS,
) {
    DASHSCOPE("Alibaba Cloud · Beijing", "https://dashscope.aliyuncs.com/compatible-mode/v1",
        "qwen-flash", "qwen3-asr-flash", SpeechApi.QWEN_ASR),
    DASHSCOPE_INTL("Alibaba Cloud · Singapore", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
        "qwen-flash", "qwen3-asr-flash", SpeechApi.QWEN_ASR),
    SILICONFLOW("SiliconFlow", "https://api.siliconflow.cn/v1",
        "deepseek-ai/DeepSeek-V4-Flash", "FunAudioLLM/SenseVoiceSmall"),
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-5.4-mini", "gpt-transcribe"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com", "deepseek-flash", "asr"),
    MOONSHOT("Moonshot · Kimi", "https://api.moonshot.cn/v1", "kimi-k3.1-pro"),
    ZHIPU("Zhipu · GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4.7-flash", "glm-asr-2512"),
    // https://console.groq.com/docs/deprecations — the old Llama default now requires enterprise access.
    GROQ("Groq", "https://api.groq.com/openai/v1", "openai/gpt-oss-120b", "whisper-large-v3-turbo"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-5.4-mini", "openai/whisper-large-v3"),
    CUSTOM("OpenAI compatible", "", "");

    val editableUrl get() = this == CUSTOM || dashScope
    val fixedSpeechModel get() = this == DEEPSEEK
    internal val dashScope get() = this == DASHSCOPE || this == DASHSCOPE_INTL
    val taskCatalogs get() = dashScope || this == SILICONFLOW || this == OPENROUTER

    internal fun accepts(url: String): Boolean {
        if (this == CUSTOM || url == baseUrl) return true
        if (!dashScope) return false
        val region = if (this == DASHSCOPE) "cn-beijing" else "ap-southeast-1"
        val workspace = url.removePrefix("https://").substringBefore('.')
        return WORKSPACE.matches(workspace) &&
            url == "https://$workspace.$region.maas.aliyuncs.com/compatible-mode/v1"
    }
}

internal enum class OnlineError {
    HTTPS_REQUIRED, INVALID_BASE_URL, ENDPOINT_IN_BASE_URL, INVALID_MODEL, KEY_REQUIRED, INVALID_KEY,
    STORAGE, TLS, NETWORK, TIMEOUT, REDIRECT, AUTH, PAYMENT, PARAMETERS, TOO_LARGE,
    RATE_LIMIT, NOT_FOUND, REJECTED, SERVER,
    UNEXPECTED_RESPONSE, INCOMPLETE, NO_SPEECH,
}

/** Never retain the URL, request, response, platform exception or any authorization material. */
internal class OnlineException(
    val reason: OnlineError,
    val httpStatus: Int? = null,
    /** Null forbids replay of this request. Later utterances are independent. */
    val retryAfterMs: Long? = 0L,
) : IOException(reason.name)

internal fun failOnline(reason: OnlineError): Nothing = throw OnlineException(reason)

internal data class OnlineProfile(
    val provider: OnlineProvider,
    val baseUrl: String = provider.baseUrl,
    val translationModel: String = provider.translationModel,
    val speechModel: String = provider.speechModel,
    val speechApi: SpeechApi = provider.speechApi,
) {
    fun configuredFor(speech: Boolean): Boolean = if (speech)
        speechApi != SpeechApi.NONE && speechModel.isNotBlank() else translationModel.isNotBlank()

    val hasTask get() = configuredFor(false) || configuredFor(true)

    /** A draft may be empty while browsing the catalog. Saving requires at least one usable task. */
    fun normalized(): OnlineProfile {
        val url = address()
        val mt = translationModel.trim()
        val asr = if (speechApi == SpeechApi.NONE) "" else speechModel.trim()
        if (provider != OnlineProvider.CUSTOM && speechApi != provider.speechApi ||
            provider.fixedSpeechModel && asr != provider.speechModel ||
            mt.isNotEmpty() && !provider.validModel(mt) || asr.isNotEmpty() && !provider.validModel(asr)) {
            failOnline(OnlineError.INVALID_MODEL)
        }
        return copy(baseUrl = url, translationModel = mt, speechModel = asr)
    }

    internal fun address(): String {
        val url = normalizeAddress(baseUrl)
        if (!provider.accepts(url)) failOnline(OnlineError.INVALID_BASE_URL)
        return url
    }

    override fun toString() = "OnlineProfile($provider)"
}

private val WORKSPACE = Regex("[a-z0-9][a-z0-9-]{0,61}[a-z0-9]")
private val MODEL = Regex("[a-zA-Z0-9_][a-zA-Z0-9._:/+@~-]{0,191}")
// https://openrouter.ai/docs/quickstart — latest aliases retain the leading tilde in requests.
private val ROUTER_ALIAS = Regex("~[a-zA-Z0-9_][a-zA-Z0-9._-]*/[a-zA-Z0-9_][a-zA-Z0-9._:+@~-]*")
private val PATH = Regex("[a-zA-Z0-9._~-]+")
private val ENDPOINTS = listOf("/chat/completions", "/audio/transcriptions", "/models", "/responses", "/tools/asr")

// Models and endpoint paths are ordinary preferences. Catch common paste mistakes
// before an unrelated provider's key can be stored in either of these fields.
private fun looksLikeKey(value: String) = value.startsWith("sk-", true) ||
    value.length >= 24 && (value.startsWith("pk-", true) || value.startsWith("gsk_", true))

internal fun OnlineProvider.validModel(id: String): Boolean {
    if (id.length > 192 || !(MODEL.matches(id) || this == OnlineProvider.OPENROUTER && ROUTER_ALIAS.matches(id)))
        return false
    return id.removePrefix("~").split('/').none(::looksLikeKey)
}

private fun normalizeAddress(value: String): String {
    val raw = value.trim()
    if (!raw.startsWith("https://", true)) failOnline(OnlineError.HTTPS_REQUIRED)
    if (raw.length > 512 || raw.any { it.code !in 33..126 } || '%' in raw) failOnline(OnlineError.INVALID_BASE_URL)
    val uri = try { URI(raw) } catch (_: Exception) { failOnline(OnlineError.INVALID_BASE_URL) }
    val host = uri.host?.lowercase() ?: failOnline(OnlineError.INVALID_BASE_URL)
    val port = uri.port
    val authority = if (port == -1) host else "$host:$port"
    if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
        !uri.rawAuthority.equals(authority, ignoreCase = true) || host.endsWith('.') ||
        port != -1 && port !in 1..65535) failOnline(OnlineError.INVALID_BASE_URL)
    val path = uri.rawPath.removeSuffix("/")
    if (path.isNotEmpty() && path.drop(1).split('/').any { it == "." || it == ".." || looksLikeKey(it) || !PATH.matches(it) }) {
        failOnline(OnlineError.INVALID_BASE_URL)
    }
    if (ENDPOINTS.any { path.endsWith(it, true) }) failOnline(OnlineError.ENDPOINT_IN_BASE_URL)
    return "https://" + (if (port == 443) host else authority) + path
}
