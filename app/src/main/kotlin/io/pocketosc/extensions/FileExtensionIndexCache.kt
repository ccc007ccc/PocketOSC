package io.pocketosc.extensions

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Independent files keep large catalog snapshots out of the preferences read at app startup. */
internal class FileExtensionIndexCache(root: File) : ExtensionIndexCacheStore {
    private val directory = File(root, "extension-catalogs")

    private fun file(url: String): File {
        val name = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).toHexString()
        return File(directory, "$name.json")
    }

    override fun read(sourceUrl: String): ExtensionIndexSnapshot? = runCatching {
        val source = file(sourceUrl)
        if (!source.isFile || source.length() !in 1..MAX_BYTES) return null
        ExtensionIndexSnapshotJson.parse(source.readBytes()).takeIf { it.sourceUrl == sourceUrl }
    }.getOrNull()

    override fun write(snapshot: ExtensionIndexSnapshot) {
        val bytes = ExtensionIndexSnapshotJson.encode(snapshot).toByteArray()
        require(bytes.size <= MAX_BYTES)
        check(directory.isDirectory || directory.mkdirs())
        val temporary = File.createTempFile("snapshot-", ".tmp", directory)
        try {
            temporary.outputStream().use { it.write(bytes); it.fd.sync() }
            Files.move(temporary.toPath(), file(snapshot.sourceUrl).toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }

    override fun remove(sourceUrl: String) {
        file(sourceUrl).delete()
    }

    private companion object {
        const val MAX_BYTES = 2L * 1024 * 1024
    }
}
