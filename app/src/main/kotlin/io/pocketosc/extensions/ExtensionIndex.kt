package io.pocketosc.extensions

import org.json.JSONObject

enum class ExtensionIndexChannel { STABLE, EXPERIMENTAL, ARCHIVED }

data class ExtensionIndexEntry(
    val manifest: ExtensionManifest,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val channel: ExtensionIndexChannel,
    val verifiedAt: String = "",
) {
    init {
        require(downloadUrl.startsWith("https://")) { "Extension download URL must use HTTPS" }
        require(SHA256.matches(sha256.lowercase())) { "Invalid extension package SHA-256" }
        require(sizeBytes > 0) { "Extension package size must be positive" }
    }

    private companion object { val SHA256 = Regex("[0-9a-f]{64}") }
}

object ExtensionIndexJson {
    fun parse(value: String): ExtensionIndexEntry = parse(JSONObject(value))

    fun parse(json: JSONObject): ExtensionIndexEntry {
        val manifest = ExtensionManifestJson.parse(json.getJSONObject("manifest"))
        val channel = when (json.getString("channel").lowercase()) {
            "stable" -> ExtensionIndexChannel.STABLE
            "experimental" -> ExtensionIndexChannel.EXPERIMENTAL
            "archived" -> ExtensionIndexChannel.ARCHIVED
            else -> error("Unknown extension index channel")
        }
        return ExtensionIndexEntry(
            manifest = manifest,
            downloadUrl = json.getString("downloadUrl"),
            sha256 = json.getString("sha256").lowercase(),
            sizeBytes = json.getLong("sizeBytes"),
            channel = channel,
            verifiedAt = json.optString("verifiedAt"),
        )
    }
}
