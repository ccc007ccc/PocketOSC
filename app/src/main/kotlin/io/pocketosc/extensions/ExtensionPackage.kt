package io.pocketosc.extensions

import io.pocketosc.network.decodeJsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal data class ExtensionPackageInfo(
    val manifest: ExtensionManifest,
    val apkFile: File,
    val apkSha256: String,
)

internal class ExtensionPackageException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

internal const val MAX_EXTENSION_PACKAGE_BYTES = 128L * 1024 * 1024
internal val SHA256_HEX = Regex("[0-9a-f]{64}")

internal fun validArchivePath(name: String): Boolean =
    name.length in 1..256 && name.none { it.isISOControl() || it == '\\' || it == ':' } &&
        name.removeSuffix("/").split('/').none { it.isBlank() || it == "." || it == ".." }

/** The whole archive is verified before reading its contents. No entry chooses a filesystem path. */
internal class ExtensionPackageValidator(
    private val maxArchiveBytes: Long = MAX_EXTENSION_PACKAGE_BYTES,
    private val maxEntryBytes: Long = 120L * 1024 * 1024,
) {
    fun validate(
        input: InputStream,
        directory: File,
        indexed: ExtensionIndexEntry? = null,
        checkActive: () -> Unit = {},
    ): ExtensionPackageInfo {
        val archive = File.createTempFile("input-", ".pocketoscx", directory)
        val apk = File(directory, "extension.apk")
        var created = false
        var complete = false
        try {
            created = apk.createNewFile()
            check(created) { "Staging directory is already in use" }
            val buffer = ByteArray(64 * 1024)
            val digest = archive.outputStream().use {
                copy(input, it, buffer, indexed?.sizeBytes ?: maxArchiveBytes, checkActive)
            }
            if (indexed != null && (archive.length() != indexed.sizeBytes || digest != indexed.sha256)) {
                throw ExtensionPackageException("Indexed archive does not match")
            }
            val info = ZipFile(archive).use { extract(it, apk, buffer, checkActive) }
            if (indexed != null && indexed.manifest != info.manifest) {
                throw ExtensionPackageException("Indexed manifest does not match")
            }
            ExtensionApkContract.validateArchive(apk, checkActive)
            checkActive()
            complete = true
            return info
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: ExtensionPackageException) {
            throw error
        } catch (error: Exception) {
            throw ExtensionPackageException("Invalid extension package", error)
        } finally {
            archive.delete()
            if (created && !complete) apk.delete()
        }
    }

    private fun extract(
        zip: ZipFile, apk: File, buffer: ByteArray, checkActive: () -> Unit,
    ): ExtensionPackageInfo {
        require(zip.size() in 3..128)
        val names = mutableSetOf<String>()
        val digests = mutableMapOf<String, String>()
        var total = 0L
        var manifest: ExtensionManifest? = null
        var checksums: JSONObject? = null
        for (entry in zip.entries()) {
            checkActive()
            val name = entry.name
            require(validArchivePath(name) && names.add(name)) { "Invalid or duplicate package path" }
            if (entry.isDirectory) {
                require(name.startsWith("licenses/") && entry.size == 0L)
                continue
            }
            val limit = when (name) {
                "manifest.json", "checksums.json" -> 64L * 1024
                "extension.apk" -> maxEntryBytes
                "icon.webp" -> 1024L * 1024
                else -> {
                    require(name.startsWith("licenses/"))
                    1024L * 1024
                }
            }
            require(entry.size in 1..minOf(limit, maxEntryBytes, maxArchiveBytes - total))
            total += entry.size
            val json = if (name == "manifest.json" || name == "checksums.json") ByteArrayOutputStream() else null
            val output = if (name == "extension.apk") apk.outputStream() else json
            val digest = output.use {
                zip.getInputStream(entry).use { source ->
                    copy(source, output, buffer, entry.size, checkActive, exact = true)
                }
            }
            if (name != "checksums.json") digests[name] = digest
            if (json != null) {
                val document = decodeJsonObject(json.toByteArray())
                if (name == "manifest.json") manifest = ExtensionManifestJson.parse(document) else checksums = document
            }
        }
        val checks = requireNotNull(checksums)
        require(checks.keys().asSequence().toSet() == digests.keys)
        for ((name, digest) in digests) {
            require(checks.stringField(name).lowercase() == digest) { "Package entry digest mismatch" }
        }
        val result = requireNotNull(manifest)
        require(result.apiVersion == EXTENSION_API_VERSION)
        return ExtensionPackageInfo(result, apk, digests.getValue("extension.apk"))
    }

    private fun copy(
        source: InputStream, sink: OutputStream?, buffer: ByteArray, limit: Long, checkActive: () -> Unit,
        exact: Boolean = false,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var remaining = limit
        while (true) {
            checkActive()
            val count = source.read(buffer)
            if (count < 0) break
            require(count > 0 && count <= remaining) { "Extension exceeds size limit" }
            remaining -= count
            digest.update(buffer, 0, count)
            sink?.write(buffer, 0, count)
        }
        require(!exact || remaining == 0L) { "Incomplete extension file" }
        return digest.digest().toHexString()
    }
}
