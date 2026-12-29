package io.pocketosc.extensions

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

internal data class ExtensionPackageInfo(
    val manifest: ExtensionManifest,
    val apkBytes: ByteArray,
    val iconBytes: ByteArray?,
    val licenses: Map<String, ByteArray>,
)

internal class ExtensionPackageException(message: String) : IllegalArgumentException(message)

/** Validates a .pocketoscx archive before any APK or model installation is attempted. */
internal class ExtensionPackageValidator(
    private val maxArchiveBytes: Long = 128L * 1024 * 1024,
    private val maxEntryBytes: Long = 120L * 1024 * 1024,
) {
    fun validate(input: InputStream): ExtensionPackageInfo {
        val entries = linkedMapOf<String, ByteArray>()
        var total = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                validatePath(entry)
                if (entry.isDirectory) continue
                if (entries.containsKey(entry.name)) throw ExtensionPackageException("Duplicate package entry")
                val bytes = readLimited(zip, maxEntryBytes) { total += it; total <= maxArchiveBytes }
                entries[entry.name] = bytes
            }
        }
        val manifestBytes = entries["manifest.json"] ?: throw ExtensionPackageException("Missing manifest.json")
        val apkBytes = entries["extension.apk"] ?: throw ExtensionPackageException("Missing extension.apk")
        val checksumsBytes = entries["checksums.json"] ?: throw ExtensionPackageException("Missing checksums.json")
        val manifest = try {
            ExtensionManifestJson.parse(String(manifestBytes, Charsets.UTF_8))
        } catch (error: Exception) {
            throw ExtensionPackageException("Invalid extension manifest: ${error.message ?: "parse error"}")
        }
        if (manifest.apiVersion > EXTENSION_API_VERSION) {
            throw ExtensionPackageException("Unsupported extension API ${manifest.apiVersion}")
        }
        verifyChecksums(checksumsBytes, entries)
        try {
            ExtensionApkContract.validateArchive(apkBytes, manifest)
        } catch (error: ExtensionApkException) {
            throw ExtensionPackageException("Invalid extension APK: ${error.message}")
        }
        val icon = entries["icon.webp"]
        val licenses = entries.filterKeys { it.startsWith("licenses/") && it != "licenses/" }
        return ExtensionPackageInfo(manifest, apkBytes, icon, licenses)
    }

    private fun verifyChecksums(bytes: ByteArray, entries: Map<String, ByteArray>) {
        val json = try { JSONObject(String(bytes, Charsets.UTF_8)) }
        catch (error: Exception) { throw ExtensionPackageException("Invalid checksums.json: ${error.message}") }
        val expectedEntries = entries.keys - "checksums.json"
        val checksumEntries = json.keys().asSequence().toSet()
        if (checksumEntries != expectedEntries) throw ExtensionPackageException("checksums.json does not cover package entries")
        for (name in expectedEntries) {
            val expected = json.optString(name).lowercase()
            if (!SHA256.matches(expected)) throw ExtensionPackageException("Missing SHA-256 for $name")
            if (sha256(entries.getValue(name)) != expected) {
                throw ExtensionPackageException("$name SHA-256 mismatch")
            }
        }
    }

    private fun validatePath(entry: ZipEntry) {
        val name = entry.name
        if (name.isBlank() || name.startsWith('/') || name.contains('\\') || name.split('/').any { it == ".." }) {
            throw ExtensionPackageException("Unsafe package path")
        }
    }

    private fun readLimited(input: InputStream, limit: Long, onBytes: (Long) -> Boolean): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var count = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            count += read
            if (count > limit || !onBytes(read.toLong())) throw ExtensionPackageException("Package is too large")
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        val SHA256 = Regex("[0-9a-f]{64}")
        const val DEFAULT_BUFFER_SIZE = 16 * 1024
    }
}
