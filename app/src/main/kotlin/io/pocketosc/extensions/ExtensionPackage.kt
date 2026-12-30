package io.pocketosc.extensions

import io.pocketosc.extension.offline.ModelPack
import io.pocketosc.extension.vosk.Pack
import io.pocketosc.extension.wetype.GRAPH_DIGEST
import io.pocketosc.extension.wetype.Mandarin
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import org.json.JSONObject

internal const val MAX_EXTENSION_PACKAGE_BYTES = 512L * 1024
internal val SHA256_HEX = Regex("[0-9a-f]{64}")
internal fun ByteArray.extensionDigest() = MessageDigest.getInstance("SHA-256").digest(this).toHexString()

internal sealed interface ProviderConfig {
    class Offline(val models: List<ModelPack>, val graph: ByteArray? = null) : ProviderConfig
    class Baidu(val devPid: Int) : ProviderConfig
    class DeepL(val targets: Map<String, String>) : ProviderConfig
    class Dictionary(val translations: Map<Pair<String, String>, String>) : ProviderConfig
}

internal class ExtensionPackageInfo(
    val manifest: ExtensionManifest,
    val config: ProviderConfig,
    val bytes: ByteArray,
) {
    val digest = bytes.extensionDigest()
    val packs get() = (config as? ProviderConfig.Offline)?.models.orEmpty()
}

internal fun ExtensionManifest.supported(): Boolean {
    val speech = capabilities == setOf(ExtensionCapability.SPEECH_RECOGNITION)
    val text = capabilities == setOf(ExtensionCapability.TRANSLATION)
    val local = runtimes == setOf(ExtensionRuntime.OFFLINE, ExtensionRuntime.LAN)
    val cloud = runtimes == setOf(ExtensionRuntime.CLOUD)
    if (languages.isEmpty() || id.startsWith("builtin.")) return false
    return when (engine) {
        "vosk" -> local && speech && languages.all { tag -> Pack.entries.any { it.language == tag } }
        "wetype-ctc" -> local && speech && languages == listOf(Mandarin.language)
        "baidu-asr" -> cloud && speech && languages == listOf("zh-CN")
        "deepl" -> cloud && text && languages.all { it in setOf("zh", "en", "ja", "ko") }
        "dictionary" -> text && runtimes == setOf(ExtensionRuntime.OFFLINE)
        else -> false
    }
}

internal fun ExtensionManifest.modelPacks(): List<ModelPack> = when (engine) {
    "wetype-ctc" -> listOf(Mandarin)
    "vosk" -> languages.mapNotNull { tag -> Pack.entries.find { it.language == tag } }
    else -> emptyList()
}

private fun JSONObject.exact(vararg keys: String) {
    require(keys().asSequence().toSet() == keys.toSet())
}

private fun config(manifest: ExtensionManifest, json: JSONObject): ProviderConfig {
    require(manifest.supported())
    return when (manifest.engine) {
        "baidu-asr" -> {
            json.exact("devPid")
            require(json.opt("devPid") == 1537)
            ProviderConfig.Baidu(json.getInt("devPid"))
        }
        "deepl" -> {
            json.exact("targets")
            val targets = json.getJSONObject("targets")
            targets.exact(*manifest.languages.toTypedArray())
            val allowed = mapOf("zh" to listOf("ZH-HANS", "ZH-HANT"), "en" to listOf("EN-US", "EN-GB"),
                "ja" to listOf("JA"), "ko" to listOf("KO"))
            ProviderConfig.DeepL(manifest.languages.associateWith { tag ->
                targets.stringField(tag).also { require(it in allowed.getValue(tag)) }
            })
        }
        "dictionary" -> {
            json.exact("translations")
            val translations = json.getJSONObject("translations")
            translations.exact(*manifest.languages.toTypedArray())
            val entries = mutableMapOf<Pair<String, String>, String>()
            for (target in manifest.languages) {
                val terms = translations.getJSONObject(target)
                require(terms.length() in 1..4096)
                for (term in terms.keys()) {
                    val value = terms.stringField(term)
                    require(term.isNotBlank() && term.length <= 1024 && term.none(Char::isISOControl))
                    require(value.isNotBlank() && value.length <= 4096 && value.none(Char::isISOControl))
                    entries[target to term] = value
                }
            }
            ProviderConfig.Dictionary(entries)
        }
        else -> {
            val list = json.getJSONArray("models")
            require(list.length() == manifest.languages.size)
            val models = manifest.modelPacks()
            models.forEachIndexed { i, pack -> require(list.opt(i) == pack.folder) }
            if (manifest.engine == "vosk") {
                json.exact("models")
                ProviderConfig.Offline(models)
            } else {
                json.exact("models", "graph")
                // Only this weightless graph has been audited. Never accept user-defined operators or paths.
                ProviderConfig.Offline(models, verifiedGraph(json.stringField("graph")))
            }
        }
    }
}

private fun verifiedGraph(encoded: String): ByteArray {
    require(encoded.length % 4 == 0)
    val input = Base64.getDecoder().decode(encoded).inputStream()
    val inflater = Inflater()
    try {
        return InflaterInputStream(input, inflater).use { stream ->
            val graph = stream.boundedBytes(512_000)
            require(inflater.finished() && inflater.remaining == 0 && input.available() == 0)
            require(graph.extensionDigest() == GRAPH_DIGEST)
            graph
        }
    } finally {
        inflater.end()
    }
}

private fun InputStream.boundedBytes(limit: Long, checkActive: () -> Unit = {}): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        checkActive()
        val n = read(buffer)
        if (n == -1) break
        require(n > 0 && n <= limit - output.size())
        output.write(buffer, 0, n)
    }
    require(output.size() > 0)
    return output.toByteArray()
}

/** No executable code, file names, host credentials or arbitrary URLs enter the engine. */
internal fun readExtension(input: InputStream, indexed: ExtensionIndexEntry? = null,
                           checkActive: () -> Unit = {}): ExtensionPackageInfo {
    val bytes = input.boundedBytes(indexed?.sizeBytes ?: MAX_EXTENSION_PACKAGE_BYTES, checkActive)
    if (indexed != null) {
        require(indexed.channel != ExtensionIndexChannel.ARCHIVED && indexed.sizeBytes == bytes.size.toLong())
        require(bytes.extensionDigest() == indexed.sha256)
    }
    val json = extensionJson(bytes)
    json.exact("format", "manifest", "config")
    require(json.opt("format") == 1)
    val manifest = ExtensionManifestJson.parse(json.getJSONObject("manifest"))
    require(manifest.apiVersion == EXTENSION_API_VERSION && (indexed == null || indexed.manifest == manifest))
    require(manifest.author.isNotBlank() && manifest.license.isNotBlank() &&
        manifest.minAppVersion.isNotBlank() && manifest.sourceUrl.isNotBlank())
    checkActive()
    return ExtensionPackageInfo(manifest, config(manifest, json.getJSONObject("config")), bytes)
}
