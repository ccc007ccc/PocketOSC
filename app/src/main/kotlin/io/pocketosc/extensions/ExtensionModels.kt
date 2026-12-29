package io.pocketosc.extensions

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
) {
    init {
        require(ID_PATTERN.matches(id)) { "Invalid extension id: $id" }
        require(PACKAGE_PATTERN.matches(packageName)) { "Invalid Android package name: $packageName" }
        require(serviceClass.isBlank() || SERVICE_PATTERN.matches(serviceClass)) {
            "Invalid extension service class: $serviceClass"
        }
        require(name.isNotBlank()) { "Extension name must not be blank" }
        require(version.isNotBlank()) { "Extension version must not be blank" }
        require(SEMVER_PATTERN.matches(version)) { "Extension version must use SemVer: $version" }
        require(apiVersion > 0) { "Extension API version must be positive" }
        require(capabilities.isNotEmpty()) { "Extension must provide a capability" }
        require(runtimes.isNotEmpty()) { "Extension must declare a runtime" }
        require(languages.all { it.isNotBlank() }) { "Extension languages must not be blank" }
        require(sourceUrl.isBlank() || sourceUrl.startsWith("https://")) {
            "Extension source URL must use HTTPS"
        }
    }

    companion object {
        private val ID_PATTERN = Regex("[a-z0-9]+(?:[._-][a-z0-9]+)*")
        private val PACKAGE_PATTERN = Regex("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)+")
        private val SERVICE_PATTERN = Regex("[A-Za-z_\\$][A-Za-z0-9_\\$]*(?:\\.[A-Za-z_\\$][A-Za-z0-9_\\$]*)+")
        private val SEMVER_PATTERN = Regex(
            "(?:0|[1-9]\\d*)\\.(?:0|[1-9]\\d*)\\.(?:0|[1-9]\\d*)" +
                "(?:-[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?"
        )
    }
}

/** Manifest parsing stays separate from package installation so it can be used by index checks too. */
object ExtensionManifestJson {
    fun parse(value: String): ExtensionManifest = parse(JSONObject(value))

    fun encode(manifest: ExtensionManifest): String = JSONObject().apply {
        put("id", manifest.id)
        put("name", manifest.name)
        put("description", manifest.description)
        put("version", manifest.version)
        put("packageName", manifest.packageName)
        put("serviceClass", manifest.serviceClass)
        put("apiVersion", manifest.apiVersion)
        put("capabilities", JSONArray().apply {
            manifest.capabilities.forEach { put(if (it == ExtensionCapability.SPEECH_RECOGNITION) "speech_recognition" else "translation") }
        })
        put("runtime", JSONArray().apply {
            manifest.runtimes.forEach { put(it.name.lowercase()) }
        })
        put("languages", JSONArray(manifest.languages))
        put("minAppVersion", manifest.minAppVersion)
        put("license", manifest.license)
        put("sourceUrl", manifest.sourceUrl)
    }.toString()

    fun parse(json: JSONObject): ExtensionManifest {
        val allowed = setOf("id", "name", "description", "version", "packageName", "serviceClass", "apiVersion",
            "capabilities", "runtime", "runtimes", "languages", "minAppVersion", "license", "sourceUrl")
        require(json.keys().asSequence().all { it in allowed }) { "Unknown extension manifest field" }
        val capabilities = json.requiredArray("capabilities").map { name ->
            when (name) {
                "speech_recognition" -> ExtensionCapability.SPEECH_RECOGNITION
                "translation" -> ExtensionCapability.TRANSLATION
                else -> error("Unknown extension capability: $name")
            }
        }
        require(capabilities.distinct().size == capabilities.size) { "Duplicate extension capability" }
        val runtimes = json.requiredArray("runtime", "runtimes").map { name ->
            when (name) {
                "cloud" -> ExtensionRuntime.CLOUD
                "offline" -> ExtensionRuntime.OFFLINE
                "lan" -> ExtensionRuntime.LAN
                else -> error("Unknown extension runtime: $name")
            }
        }
        require(runtimes.distinct().size == runtimes.size) { "Duplicate extension runtime" }
        val id = json.getString("id")
        return ExtensionManifest(
            id = id,
            name = json.getString("name"),
            description = json.optString("description"),
            version = json.getString("version"),
            packageName = json.optString("packageName").takeIf(String::isNotBlank) ?: defaultExtensionPackageName(id),
            serviceClass = json.optString("serviceClass"),
            apiVersion = json.optInt("apiVersion", EXTENSION_API_VERSION),
            capabilities = capabilities.toSet(),
            runtimes = runtimes.toSet(),
            languages = json.optionalArray("languages"),
            minAppVersion = json.optString("minAppVersion"),
            license = json.optString("license"),
            sourceUrl = json.optString("sourceUrl"),
        )
    }

    private fun JSONObject.requiredArray(vararg names: String): List<String> {
        val key = names.firstOrNull { has(it) } ?: error("Missing ${names.first()}")
        return getJSONArray(key).strings()
    }

    private fun JSONObject.optionalArray(name: String): List<String> =
        if (has(name) && !isNull(name)) getJSONArray(name).strings() else emptyList()

    private fun JSONArray.strings(): List<String> = buildList(length()) {
        for (index in 0 until length()) add(getString(index))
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
)

enum class ExtensionSource { BUILTIN, PACKAGE, LAN }

enum class ExtensionTask {
    SPEECH,
    TRANSLATION,
}

data class ExtensionRoute(val extensionId: String? = null) {
    val isLocal: Boolean get() = extensionId == null
}

/** 16 kHz mono PCM16LE is shared by built-in and external speech adapters. */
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
    data class Partial(val text: String, val confidence: Float? = null) : RecognitionEvent
    data class Final(val text: String, val confidence: Float? = null) : RecognitionEvent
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
