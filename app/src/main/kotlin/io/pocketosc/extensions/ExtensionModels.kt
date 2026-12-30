package io.pocketosc.extensions

import io.pocketosc.network.decodeJsonObject
import io.pocketosc.updates.SemanticVersion
import java.net.URI
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

/** Public API version used by extension manifests and service adapters. */
const val EXTENSION_API_VERSION = ExtensionServiceProtocol.API_VERSION

private fun defaultExtensionPackageName(id: String): String = id.split('.').joinToString(".") { segment ->
    val normalized = segment.replace('-', '_')
    if (normalized.firstOrNull()?.isDigit() == true) "x_$normalized" else normalized
}

/** Capabilities are intentionally independent so speech and translation can be routed separately. */
enum class ExtensionCapability {
    SPEECH_RECOGNITION,
    TRANSLATION,
}

enum class ExtensionRuntime {
    CLOUD,
    OFFLINE,
    LAN,
}

enum class ExtensionStatus {
    INSTALLED,
    DISABLED,
    UNAVAILABLE,
    ERROR,
}

data class ExtensionManifest(
    val id: String,
    val name: String,
    val description: String = "",
    val version: String,
    val packageName: String = defaultExtensionPackageName(id),
    val serviceClass: String = "",
    val apiVersion: Int = EXTENSION_API_VERSION,
    val capabilities: Set<ExtensionCapability>,
    val runtimes: Set<ExtensionRuntime>,
    val languages: List<String> = emptyList(),
    val minAppVersion: String = "",
    val license: String = "",
    val sourceUrl: String = "",
    val author: String = "",
) {
    init {
        require(id.length <= 96 && ID_PATTERN.matches(id)) { "Invalid extension id: $id" }
        require(packageName.length <= 255 && PACKAGE_PATTERN.matches(packageName)) { "Invalid Android package name: $packageName" }
        require(serviceClass.isEmpty() || serviceClass.length <= 255 && SERVICE_PATTERN.matches(serviceClass)) {
            "Invalid extension service class: $serviceClass"
        }
        require(name.isNotBlank() && name.length <= 128)
        require(description.length <= 1024 && author.length <= 128 && license.length <= 128)
        require(listOf(name, description, author, license).none { field -> field.any(Char::isISOControl) })
        require(SemanticVersion.parse(version) != null) { "Invalid extension version" }
        require(minAppVersion.isEmpty() || SemanticVersion.parse(minAppVersion) != null) { "Invalid host version" }
        require(apiVersion > 0) { "Extension API version must be positive" }
        require(capabilities.isNotEmpty() && runtimes.isNotEmpty())
        require(languages.size <= 256 && languages.distinct().size == languages.size &&
            languages.all { it.isNotBlank() && it.length <= 64 && it.none(Char::isISOControl) })
        require(sourceUrl.isEmpty() || validHttpsUrl(sourceUrl)) { "Invalid extension source URL" }
    }

    internal fun compatibleWith(hostVersion: String): Boolean {
        if (apiVersion != EXTENSION_API_VERSION) return false
        if (minAppVersion.isEmpty()) return true
        val installed = SemanticVersion.parseTag(hostVersion) ?: return false
        return installed >= checkNotNull(SemanticVersion.parse(minAppVersion))
    }

    companion object {
        private val ID_PATTERN = Regex("[a-z0-9]+(?:[._-][a-z0-9]+)*")
        private val PACKAGE_PATTERN = Regex("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)+")
        private val SERVICE_PATTERN = Regex("[A-Za-z_\\$][A-Za-z0-9_\\$]*(?:\\.[A-Za-z_\\$][A-Za-z0-9_\\$]*)+")
    }
}

internal fun validHttpsUrl(value: String, query: Boolean = false): Boolean = runCatching {
    val uri = URI(value)
    value.length <= 2048 && uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
        uri.rawFragment == null && (query || uri.rawQuery == null) && (uri.port == -1 || uri.port in 1..65535)
}.getOrDefault(false)

internal fun JSONObject.stringField(key: String, optional: Boolean = false): String {
    if (optional && !has(key)) return ""
    return requireNotNull(opt(key) as? String) { "Expected string in $key" }
}

/** A package manifest always identifies an Android service. LAN uses its own TXT representation. */
object ExtensionManifestJson {
    private val fields = setOf("id", "name", "description", "version", "packageName", "serviceClass", "apiVersion",
        "capabilities", "runtime", "languages", "minAppVersion", "license", "sourceUrl", "author")

    fun parse(value: String): ExtensionManifest = parse(decodeJsonObject(value.toByteArray()))

    fun encode(manifest: ExtensionManifest): String = JSONObject().apply {
        put("id", manifest.id)
        put("name", manifest.name)
        put("version", manifest.version)
        put("packageName", manifest.packageName)
        put("serviceClass", manifest.serviceClass)
        put("apiVersion", manifest.apiVersion)
        put("capabilities", JSONArray(manifest.capabilities.map { it.name.lowercase() }))
        put("runtime", JSONArray(manifest.runtimes.map { it.name.lowercase() }))
        if (manifest.languages.isNotEmpty()) put("languages", JSONArray(manifest.languages))
        if (manifest.description.isNotEmpty()) put("description", manifest.description)
        if (manifest.minAppVersion.isNotEmpty()) put("minAppVersion", manifest.minAppVersion)
        if (manifest.license.isNotEmpty()) put("license", manifest.license)
        if (manifest.sourceUrl.isNotEmpty()) put("sourceUrl", manifest.sourceUrl)
        if (manifest.author.isNotEmpty()) put("author", manifest.author)
    }.toString()

    fun parse(json: JSONObject): ExtensionManifest {
        require(json.keys().asSequence().all { it in fields }) { "Unknown extension manifest field" }
        val id = json.stringField("id")
        require(!id.startsWith("builtin.")) { "Reserved extension id" }
        val service = json.stringField("serviceClass")
        require(service.isNotEmpty())
        return ExtensionManifest(
            id = id,
            name = json.stringField("name"),
            description = json.stringField("description", optional = true),
            version = json.stringField("version"),
            packageName = json.stringField("packageName"),
            serviceClass = service,
            apiVersion = requireNotNull(json.opt("apiVersion") as? Int),
            capabilities = json.strings("capabilities", 2).mapTo(linkedSetOf()) { value ->
                requireNotNull(ExtensionCapability.entries.find { it.name.lowercase() == value })
            },
            runtimes = json.strings("runtime", 3).mapTo(linkedSetOf()) { value ->
                requireNotNull(ExtensionRuntime.entries.find { it.name.lowercase() == value })
            },
            languages = if (json.has("languages")) json.strings("languages", 256) else emptyList(),
            minAppVersion = json.stringField("minAppVersion", optional = true),
            license = json.stringField("license", optional = true),
            sourceUrl = json.stringField("sourceUrl", optional = true),
            author = json.stringField("author", optional = true),
        ).also {
            if (json.has("sourceUrl")) require(it.sourceUrl.isNotEmpty())
            if (json.has("minAppVersion")) require(it.minAppVersion.isNotEmpty())
        }
    }

    private fun JSONObject.strings(key: String, limit: Int): List<String> {
        val array = requireNotNull(optJSONArray(key))
        require(array.length() <= limit)
        val values = List(array.length()) { requireNotNull(array.opt(it) as? String) }
        require(values.distinct().size == values.size) { "Duplicate $key" }
        return values
    }
}

/** Small TXT-record representation used by the LAN extension DNS-SD discovery. */
object LanExtensionAdvertisement {
    fun attributes(manifest: ExtensionManifest): Map<String, ByteArray> {
        val values = linkedMapOf(
            "id" to (manifest.id to 96),
            "name" to (manifest.name to 96),
            "version" to (manifest.version to 48),
            "api" to (manifest.apiVersion.toString() to 8),
            "caps" to (manifest.capabilities.joinToString(",") {
                if (it == ExtensionCapability.SPEECH_RECOGNITION) "speech_recognition" else "translation"
            } to 64),
            "runtime" to (manifest.runtimes.joinToString(",") { it.name.lowercase() } to 32),
            "langs" to (manifest.languages.joinToString(",") to 120),
        )
        return values.filterValues { it.first.isNotEmpty() }.mapValues { (_, pair) ->
            val bytes = pair.first.toByteArray(Charsets.UTF_8)
            require(bytes.size <= pair.second) { "LAN advertisement field is too large" }
            bytes
        }
    }

    fun parse(attributes: Map<String, ByteArray?>): ExtensionManifest? = runCatching {
        fun field(key: String, maxBytes: Int): String {
            val bytes = attributes[key] ?: error("Missing $key")
            require(bytes.isNotEmpty() && bytes.size <= maxBytes)
            require(bytes.all { (it.toInt() and 0xff) >= 0x20 && (it.toInt() and 0xff) != 0x7f })
            val value = bytes.decodeToString(throwOnInvalidSequence = true)
            require(value.none(Char::isISOControl))
            return value
        }
        val capabilityNames = field("caps", 64).split(',')
        val capabilities = capabilityNames.map {
            when (it) {
                "speech_recognition" -> ExtensionCapability.SPEECH_RECOGNITION
                "translation" -> ExtensionCapability.TRANSLATION
                else -> error("Unknown capability")
            }
        }.toSet()
        require(capabilities.size == capabilityNames.size)
        val runtimeNames = field("runtime", 32).split(',')
        val runtimes = runtimeNames.map {
            when (it) {
                "cloud" -> ExtensionRuntime.CLOUD
                "offline" -> ExtensionRuntime.OFFLINE
                "lan" -> ExtensionRuntime.LAN
                else -> error("Unknown runtime")
            }
        }.toSet()
        require(runtimes.size == runtimeNames.size && ExtensionRuntime.LAN in runtimes)
        val languageBytes = attributes["langs"]
        if (languageBytes != null) require(languageBytes.size <= 120)
        val languageField = languageBytes?.decodeToString(throwOnInvalidSequence = true).orEmpty()
        require(languageField.none(Char::isISOControl))
        val languages = languageField.split(',').filter(String::isNotBlank)
        val id = field("id", 96)
        ExtensionManifest(
            id = id, name = field("name", 96), version = field("version", 48),
            packageName = "io.pocketosc.lan.provider", apiVersion = field("api", 8).toInt(),
            capabilities = capabilities, runtimes = runtimes, languages = languages,
        ).also { require(it.apiVersion <= EXTENSION_API_VERSION) }
    }.getOrNull()
}

data class ExtensionRecord(
    val manifest: ExtensionManifest,
    val status: ExtensionStatus = ExtensionStatus.INSTALLED,
    val routeId: String = manifest.id,
    val source: ExtensionSource = ExtensionSource.PACKAGE,
    val endpoint: String? = null,
    val identity: ExtensionIdentity? = null,
)

enum class ExtensionSource { PACKAGE, LAN }

enum class ExtensionTask {
    SPEECH,
    TRANSLATION,
}

data class ExtensionRoute(val extensionId: String? = null) {
    val isLocal: Boolean get() = extensionId == null
}

/** 16 kHz mono PCM16LE is used by the speech IPC and LAN transports. */
data class AudioFrame(
    val pcm16le: ByteArray,
    val sampleRateHz: Int = SAMPLE_RATE_HZ,
    val channels: Int = CHANNELS,
) {
    init {
        require(sampleRateHz == SAMPLE_RATE_HZ) { "Audio must use 16 kHz" }
        require(channels == CHANNELS) { "Audio must be mono" }
        require(pcm16le.isNotEmpty() && pcm16le.size % 2 == 0) { "Audio must contain PCM16LE samples" }
        require(pcm16le.size <= FRAME_BYTES) { "Audio frame must be at most 20 ms" }
    }

    val durationMs: Int get() = pcm16le.size * 1000 / 2 / sampleRateHz

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val CHANNELS = 1
        const val FRAME_DURATION_MS = 20
        const val FRAME_BYTES = SAMPLE_RATE_HZ * FRAME_DURATION_MS / 1000 * 2
    }
}

data class RecognitionRequest(
    val language: String? = null,
    val hints: List<String> = emptyList(),
)

sealed interface RecognitionEvent {
    data class Partial(val text: String, val confidence: Float? = null, val language: String? = null) : RecognitionEvent
    data class Final(val text: String, val confidence: Float? = null, val language: String? = null) : RecognitionEvent
    data class Error(val code: String, val message: String) : RecognitionEvent
}

interface ExtensionRecognizer {
    suspend fun open(request: RecognitionRequest): RecognitionSession
}

interface RecognitionSession {
    val events: Flow<RecognitionEvent>
    suspend fun pushAudio(frame: AudioFrame)
    suspend fun finish()
    suspend fun cancel()
}

data class TranslationRequest(
    val text: String,
    val sourceLanguage: String? = null,
    val targetLanguage: String,
)

data class TranslationResult(
    val text: String,
    val sourceLanguage: String? = null,
    val targetLanguage: String,
)

interface ExtensionTranslator {
    suspend fun translate(request: TranslationRequest): TranslationResult
}
