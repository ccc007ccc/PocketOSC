package io.pocketosc.extensions

import io.pocketosc.network.decodeJsonObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import org.json.JSONObject

internal data class PreparedExtension(
    val record: ExtensionRecord,
    val apkFile: File,
    val requested: Boolean = false,
) {
    val manifest get() = record.manifest
}

internal fun File.apkDigest(checkActive: () -> Unit = {}): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    inputStream().use { input ->
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().toHexString()
}

/** One pending APK per host. Publish metadata only after all archive and package checks succeed. */
internal class ExtensionStaging(private val directory: File) {
    private val metadata = File(directory, "stage.json")
    private val requested = File(directory, "requested")
    private val apk = File(directory, "extension.apk")

    fun prepare(
        input: InputStream,
        indexed: ExtensionIndexEntry?,
        checkActive: () -> Unit,
        validate: (ExtensionPackageInfo) -> ExtensionIdentity,
    ): PreparedExtension {
        check(!metadata.exists())
        clear()
        check(directory.mkdirs())
        var complete = false
        try {
            val info = ExtensionPackageValidator().validate(input, directory, indexed, checkActive)
            val identity = validate(info)
            require(identity.apkSha256 == info.apkSha256)
            val record = ExtensionRecord(info.manifest, identity = identity)
            val data = JSONObject().put("manifest", JSONObject(ExtensionManifestJson.encode(info.manifest)))
                .put("identity", identity.json())
            val temp = File(directory, "stage.tmp")
            temp.writeText(data.toString())
            checkActive()
            check(temp.renameTo(metadata))
            complete = true
            return PreparedExtension(record, apk)
        } finally {
            if (!complete) clear()
        }
    }

    fun recover(checkActive: () -> Unit): PreparedExtension? {
        if (!directory.exists()) return null
        if (!metadata.isFile || metadata.length() !in 1..128L * 1024 || !apk.isFile ||
            apk.length() !in 1..MAX_EXTENSION_PACKAGE_BYTES) {
            clear()
            return null
        }
        val json = decodeJsonObject(metadata.readBytes())
        require(json.keys().asSequence().toSet() == setOf("manifest", "identity"))
        val manifest = ExtensionManifestJson.parse(json.getJSONObject("manifest"))
        val identity = ExtensionIdentity.parse(json.getJSONObject("identity"))
        require(apk.apkDigest(checkActive) == identity.apkSha256)
        return PreparedExtension(ExtensionRecord(manifest, identity = identity), apk, requested.isFile)
    }

    fun requestInstall() {
        check(metadata.isFile && apk.isFile)
        check(requested.isFile || requested.createNewFile())
    }

    fun cancelRequest() {
        check(!requested.exists() || requested.delete())
    }

    fun clear() {
        if (directory.exists()) check(directory.deleteRecursively())
    }
}
