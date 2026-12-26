package io.pocketfbt.components

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

internal data class Stored(val bytes: Long, val ready: Boolean, val disk: Long = bytes)

/** One staging directory per immutable revision. Only a complete directory can be opened. */
internal class ComponentStore(root: File, val spec: Component, private val legacy: File? = null) {
    private val home = File(root, spec.id)
    val installed = File(home, spec.revision)
    private val stage = File(home, spec.revision + ".pending")
    private val files = spec.files
    private fun Artifact.target() = File(stage, name)
    private fun Artifact.partial() = File(stage, "$name.part")
    private fun Artifact.temporary() = File(stage, "$name.tmp")

    private fun valid(file: File, bytes: Long, digest: String): Boolean {
        if (!file.isFile || Files.isSymbolicLink(file.toPath()) || file.length() != bytes) return false
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
            }
        }
        return hash.digest().hex() == digest
    }

    /** Check again before loading executable code, even after a successful cold scan. */
    fun verified() = installed.isDirectory && !Files.isSymbolicLink(installed.toPath()) &&
        installed.list()?.toSet() == files.map { it.name }.toSet() &&
        files.all { valid(File(installed, it.name), it.bytes, it.digest) }

    private fun ensureStage() {
        if (!stage.isDirectory && !stage.mkdirs() && !stage.isDirectory) throw DownloadError("无法创建组件目录。")
    }

    // Adopt the existing pose weights and interrupted transfers without duplicating them.
    private fun migrate(file: Artifact) {
        if (legacy == null || file.target().exists() || file.partial().exists()) return
        val complete = File(legacy, file.name)
        val partial = File(legacy, file.name + ".part")
        val old = when {
            complete.isFile && valid(complete, file.bytes, file.digest) -> complete
            partial.isFile && !Files.isSymbolicLink(partial.toPath()) -> partial
            else -> return
        }
        ensureStage()
        Files.move(old.toPath(), file.partial().toPath(), ATOMIC_MOVE)
    }

    fun inspect(): Stored {
        if (installed.exists()) {
            if (verified()) {
                stage.erase()
                return measure(true)
            }
            installed.erase()
        }
        for (file in files) {
            Files.deleteIfExists(file.temporary().toPath())
            if (file.target().exists() && !valid(file.target(), file.bytes, file.digest))
                Files.delete(file.target().toPath())
            migrate(file)
            val part = file.partial()
            if (file.target().exists() || part.length() > file.transferBytes || Files.isSymbolicLink(part.toPath()))
                Files.deleteIfExists(part.toPath())
            else if (part.length() == file.transferBytes) {
                try { installFile(file) } catch (e: DownloadError) {
                    if (part.exists()) throw e // Corrupt data was discarded. Retain other failures.
                }
            }
        }
        val complete = files.all { it.target().exists() }
        if (complete) publish()
        return measure(complete)
    }

    // Used after interruptions, including failed removal. A leftover directory can be incomplete.
    fun stored() = measure(try { verified() } catch (_: IOException) { false })

    private fun measure(complete: Boolean): Stored {
        val bytes = if (complete) spec.transferBytes else files.sumOf {
            if (it.target().isFile) it.transferBytes else it.partial().length().coerceAtMost(it.transferBytes)
        }
        val disk = if (home.isDirectory) home.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
        return Stored(bytes, complete, disk)
    }

    private fun File.erase() {
        if (exists() && !deleteRecursively()) throw DownloadError("无法移除本地文件，请重试。")
    }

    fun discardPartial() = stage.erase()
    fun remove() {
        home.erase()
        if (legacy != null) for (file in files) {
            Files.deleteIfExists(File(legacy, file.name).toPath())
            Files.deleteIfExists(File(legacy, file.name + ".part").toPath())
        }
    }

    private fun installFile(file: Artifact) {
        val part = file.partial()
        val slice = file.slice
        fun reject(): Nothing {
            Files.deleteIfExists(part.toPath())
            throw DownloadError("文件校验失败，已清除损坏的文件，请重试。")
        }
        val ready = if (slice == null) part else file.temporary()
        try {
            if (slice != null) {
                if (!valid(part, slice.length, slice.digest)) reject()
                val decoder = Inflater(true)
                try {
                    InflaterInputStream(part.inputStream(), decoder, 64 * 1024).use { input ->
                        FileOutputStream(ready).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var remaining = file.bytes
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                if (n > remaining) reject()
                                output.write(buffer, 0, n)
                                remaining -= n
                            }
                            if (!decoder.finished() || remaining != 0L) reject()
                            output.fd.sync()
                        }
                    }
                } finally { decoder.end() }
            }
            if (!valid(ready, file.bytes, file.digest)) reject()
            if (!ready.setReadOnly()) throw DownloadError("无法将组件设为只读。")
            Files.move(ready.toPath(), file.target().toPath(), ATOMIC_MOVE)
            Files.deleteIfExists(part.toPath())
        } finally { Files.deleteIfExists(file.temporary().toPath()) }
    }

    private fun publish() {
        if (stage.list()?.toSet() != files.map { it.name }.toSet()) throw DownloadError("组件目录异常，请清除进度。")
        Files.move(stage.toPath(), installed.toPath(), ATOMIC_MOVE)
    }

    /** Progress is measured in network bytes. Disk space accounts for the expanded libraries. */
    suspend fun install(transfer: Transfer, progress: suspend (Long, Boolean) -> Unit): Stored {
        val saved = inspect()
        if (saved.ready) return saved
        ensureStage()
        val missing = files.filterNot { it.target().isFile }
        val required = missing.sumOf { it.bytes - if (it.slice == null) it.partial().length() else 0L } +
            missing.maxOf { if (it.slice == null) 0L else it.transferBytes - it.partial().length() }
        if (stage.usableSpace < required) throw DownloadError("存储空间不足，请清理后重试。")
        var completed = spec.transferBytes - missing.sumOf { it.transferBytes }
        for (file in missing) {
            transfer.checkActive()
            if (file.partial().length() < file.transferBytes)
                transfer.fetch(file, file.partial()) { progress(completed + it, false) }
            transfer.checkActive()
            completed += file.transferBytes
            progress(completed, true)
            transfer.checkActive()
            installFile(file)
        }
        transfer.checkActive()
        publish()
        return measure(true)
    }
}
