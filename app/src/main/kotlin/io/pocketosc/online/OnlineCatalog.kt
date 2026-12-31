package io.pocketosc.online

private val snapshot = Regex("""-\d{4}-\d{2}-\d{2}$""")
internal fun String.modelFamily() = lowercase().replace(snapshot, "")

private enum class ModelUse { SPEECH, TEXT, OTHER, UNKNOWN }

// The hosted file API accepts bounded, non-streaming WAV requests. A live session is a different API.
// https://developers.openai.com/api/docs/guides/transcription
private val openAiSpeech = setOf("gpt-transcribe", "gpt-4o-transcribe", "gpt-4o-mini-transcribe",
    "gpt-4o-transcribe-diarize", "whisper-1")
private val openAiOther = setOf("gpt-5-pro", "gpt-5.2-pro", "gpt-5.4-pro", "gpt-5.5-pro", "o1-pro", "o3-pro",
    "gpt-5-codex", "gpt-5.1-codex", "gpt-5.1-codex-mini", "gpt-5.1-codex-max", "gpt-5.2-codex", "gpt-5.3-codex",
    "o3-deep-research", "o4-mini-deep-research", "gpt-3.5-turbo-instruct", "davinci-002", "babbage-002")
private val openAiText = Regex("""(?:gpt-(?:[456](?:\.\d+)?|4o|3\.5-turbo)|o[134])(?:-mini|-nano|-turbo|-chat-latest|-luna|-terra|-sol|-astra)?""")
private val glmText = Regex("""glm-[45](?:\.\d+)?v?(?:-airx?|-flashx?|-turbo|-plus|-long|-thinking-flashx?)?""")

private fun String.inFamily(vararg names: String) = names.any { this == it || startsWith("$it-") }

/** Classify only IDs whose task is known for this provider. Do not apply upstream naming
 * conventions to aggregators: even a branded filetrans model can be synchronous on OpenRouter. */
private fun OnlineProvider.useOf(id: String): ModelUse {
    if (this == OnlineProvider.CUSTOM) return ModelUse.UNKNOWN
    if (speechModel.isNotEmpty() && id.equals(speechModel, true)) return ModelUse.SPEECH
    if (id.equals(translationModel, true)) return ModelUse.TEXT
    val name = id.modelFamily()
    return when (this) {
        OnlineProvider.DASHSCOPE, OnlineProvider.DASHSCOPE_INTL -> when {
            dashScopeAsr(name) != null -> ModelUse.SPEECH
            name.startsWith("qwen") && "-asr" in name &&
                name.split('-').any { it in setOf("filetrans", "realtime", "message", "streaming") } -> ModelUse.OTHER
            name in setOf("qwen-mt-flash", "qwen-mt-lite", "qwen-mt-plus", "qwen-plus",
                "qwen-flash", "qwen-max", "qwen-turbo") -> ModelUse.TEXT
            name.inFamily("paraformer", "fun-asr", "cosyvoice", "qwen-tts", "qwen3-tts") -> ModelUse.OTHER
            else -> ModelUse.UNKNOWN
        }
        OnlineProvider.OPENAI -> when {
            name in openAiSpeech -> ModelUse.SPEECH
            name in openAiOther || name.inFamily("gpt-live", "gpt-realtime", "gpt-4o-realtime",
                "gpt-4o-mini-realtime", "tts", "gpt-4o-mini-tts", "dall-e", "gpt-image", "sora",
                "omni-moderation", "text-moderation", "text-embedding", "computer-use-preview") -> ModelUse.OTHER
            name == "chat-latest" || openAiText.matches(name) -> ModelUse.TEXT
            else -> ModelUse.UNKNOWN
        }
        OnlineProvider.GROQ -> when {
            name == "whisper-large-v3" || name == "whisper-large-v3-turbo" -> ModelUse.SPEECH
            name.inFamily("canopylabs/orpheus", "meta-llama/llama-prompt-guard", "openai/gpt-oss-safeguard") -> ModelUse.OTHER
            name in setOf("openai/gpt-oss-20b", "openai/gpt-oss-120b", "llama-3.3-70b-versatile",
                "llama-3.1-8b-instant", "qwen/qwen3.8-27b") -> ModelUse.TEXT
            else -> ModelUse.UNKNOWN
        }
        OnlineProvider.ZHIPU -> when {
            name == "glm-asr-2512" -> ModelUse.SPEECH
            name.inFamily("glm-tts", "glm-realtime", "glm-image", "glm-ocr", "cogview", "cogvideo", "embedding") -> ModelUse.OTHER
            glmText.matches(name) -> ModelUse.TEXT
            else -> ModelUse.UNKNOWN
        }
        OnlineProvider.SILICONFLOW -> when {
            name == "funaudiollm/sensevoicesmall" || name == "teleai/telespeechasr" -> ModelUse.SPEECH
            name.removePrefix("pro/").startsWith("deepseek-ai/deepseek-") -> ModelUse.TEXT
            else -> ModelUse.UNKNOWN
        }
        OnlineProvider.OPENROUTER -> when {
            name.endsWith(":batch") -> ModelUse.OTHER
            name.startsWith("openai/") && (name.removePrefix("openai/") in openAiSpeech ||
                name.inFamily("openai/whisper-large-v3")) -> ModelUse.SPEECH
            else -> ModelUse.UNKNOWN
        }
        else -> ModelUse.UNKNOWN
    }
}

internal fun OnlineProvider.supportsCatalogId(id: String, speech: Boolean): Boolean = when (useOf(id)) {
    ModelUse.SPEECH -> speech && !fixedSpeechModel
    ModelUse.TEXT -> !speech
    ModelUse.OTHER -> false
    // Unknown deployments can always be entered by hand. For a mixed list, only offer
    // known file transcribers in the speech picker. A custom catalog is opaque.
    ModelUse.UNKNOWN -> !speech || this == OnlineProvider.CUSTOM || taskCatalogs && !dashScope
}

/** Validate at save and again immediately before the selected task. Loading an old
 * record must not discard the key or break the unaffected half of the account. */
internal fun OnlineProfile.checkModel(speech: Boolean) {
    val id = model(speech)
    if (!configuredFor(speech) || !provider.validModel(id)) failOnline(OnlineError.INVALID_MODEL)
    val use = provider.useOf(id)
    if (use == ModelUse.OTHER || speech && use == ModelUse.TEXT || !speech && use == ModelUse.SPEECH)
        failOnline(OnlineError.INVALID_MODEL)
}
