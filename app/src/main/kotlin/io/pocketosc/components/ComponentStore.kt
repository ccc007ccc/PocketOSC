package io.pocketosc.components

import android.annotation.SuppressLint
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

internal data class Stored(val bytes: Long, val ready: Boolean, val disk: Long = bytes)
private const val DAMAGED_FILE = "文件校验失败，已清除损坏的文件，请重试。"

/** Additional storage from this point, including the compressed slice during extraction. */
internal data class InstallCost(val download: Long, val growth: Long, val peak: Long) {
    operator fun plus(other: InstallCost) =
        InstallCost(download + other.download, growth + other.growth, peak + other.peak)

    companion object {
        val NONE = InstallCost(0, 0, 0)
    }
}

// Use the same conservative value for the preflight UI and the actual installation.
// StorageManager.getAllocatableBytes includes other apps' caches we do not request to evict.
@SuppressLint("UsableSpace")
internal fun File.availableDownloadBytes(): Long = usableSpace

/** One staging directory per immutable revision. Only a complete directory can be opened. */
internal class ComponentStore(
    private val root: File, val spec: Component, private val legacy: File? = null,
    private val identity: FileIdentityReader?,
) {
    private val home = File(root, spec.id)
    val installed = File(home, spec.revision)
    private val stage = File(home, spec.revision + ".pending")
    private val files = spec.files
    // One store per immutable component revision. Never shared with another
    // repository, persisted, or populated by the download/staging path.
    private val checked = mutableMapOf<Artifact, FileIdentity>()
    private fun Artifact.target() = File(stage, name)
    private fun Artifact.partial() = File(stage, "$name.part")
    private fun Artifact.temporary() = File(stage, "$name.tmp")

    private fun expectedFile(file: File, bytes: Long) =
        file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() == bytes

    private fun digestMatches(input: FileInputStream, digest: String, transfer: Transfer? = null): Boolean {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            transfer?.checkActive()
            val n = input.read(buffer)
            if (n < 0) break
            hash.update(buffer, 0, n)
        }
        return hash.digest().hex() == digest
    }

    private fun valid(file: File, bytes: Long, digest: String, transfer: Transfer? = null): Boolean {
        if (!expectedFile(file, bytes) || identity?.read(file, null)?.singleFile == false) return false
        return file.inputStream().use { digestMatches(it, digest, transfer) }
    }

    private fun linkedHome() = Files.isSymbolicLink(root.toPath()) || Files.isSymbolicLink(home.toPath())

    private fun exactLayout() = !linkedHome() && installed.isDirectory && !Files.isSymbolicLink(installed.toPath()) &&
        installed.list()?.toSet() == files.map { it.name }.toSet()

    /** Called with this store locked. A successful SHA binds to the opened inode,
     *  not to a path or an (mtime, length) pair. A mismatch drops the old stamp. */
    private fun <T : Any> readInstalled(artifact: Artifact, reuse: Boolean, read: (FileInputStream) -> T): T? {
        val previous = checked.remove(artifact)
        val path = File(installed, artifact.name)
        if (!expectedFile(path, artifact.bytes)) return null
        val before = identity?.read(path, null)
        if (before != null && (!before.singleFile || before.bytes != artifact.bytes)) return null
        val remember = spec.kind == Kind.MODEL && before != null && before.reusable(System.currentTimeMillis() / 1000)
        return path.inputStream().use { stream ->
            if (identity?.read(path, stream) != before) return null
            val hit = reuse && remember && previous == before
            if (!hit && !digestMatches(stream, artifact.digest)) return null
            if (identity?.read(path, stream) != before || identity?.read(path, null) != before) return null
            if (remember) checked[artifact] = checkNotNull(before)
            read(stream)
        }
    }

    /** Cold scans, recovery, and every runtime lease always verify every digest. */
    @Synchronized fun verified(forLoad: Boolean = false): Boolean {
        if (!forLoad) checked.clear()
        if (!exactLayout()) {
            checked.clear()
            return false
        }
        return files.all { readInstalled(it, forLoad) { true } == true }
    }

    /** Recheck on the same descriptor used for mapping, even if a lease is long-lived. */
    @Synchronized fun map(artifact: Artifact): ByteBuffer {
        require(spec.kind == Kind.MODEL && artifact in files)
        check(exactLayout())
        return checkNotNull(readInstalled(artifact, reuse = true) {
            it.channel.map(FileChannel.MapMode.READ_ONLY, 0, artifact.bytes)
        }) { "Model unavailable: ${artifact.name}" }
    }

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

    fun inspect(transfer: Transfer? = null): Stored {
        if (linkedHome() || Files.isSymbolicLink(stage.toPath())) throw DownloadError("组件目录异常，请清除进度。")
        if (installed.exists()) {
            if (verified()) {
                stage.erase()
                return measure(true)
            }
            // Keep other good files in a damaged multi-file installation. Recheck them
            // below as staged files. Never load a partially repaired directory.
            if (installed.isDirectory && !Files.isSymbolicLink(installed.toPath())) {
                ensureStage()
                for (file in files) {
                    val old = File(installed, file.name)
                    if (old.isFile && !Files.isSymbolicLink(old.toPath()) && old.length() == file.bytes &&
                        !file.target().exists()) Files.move(old.toPath(), file.target().toPath(), ATOMIC_MOVE)
                }
            }
            installed.erase()
        }
        for (file in files) {
            transfer?.checkActive()
            Files.deleteIfExists(file.temporary().toPath())
            if (file.target().exists() && !valid(file.target(), file.bytes, file.digest, transfer))
                Files.delete(file.target().toPath())
            migrate(file)
            val part = file.partial()
            if (file.target().exists() || part.length() > file.transferBytes || Files.isSymbolicLink(part.toPath()))
                Files.deleteIfExists(part.toPath())
            else if (part.length() == file.transferBytes) {
                try { installFile(file, transfer) } catch (e: DownloadError) {
                    if (part.exists()) throw e // Corrupt data was discarded. Retain other failures.
                }
            }
        }
        val complete = files.all { it.target().exists() }
        transfer?.checkActive()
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
        if (Files.isSymbolicLink(toPath())) {
            Files.delete(toPath())
        } else if (exists()) {
            if (isDirectory) listFiles()?.forEach { it.erase() }
            if (!delete()) throw DownloadError("无法移除本地文件，请重试。")
        }
    }

    fun discardPartial() = stage.erase()
    @Synchronized fun remove() {
        checked.clear()
        if (Files.isSymbolicLink(root.toPath())) throw DownloadError("组件目录异常，请清除进度。")
        home.erase()
        if (legacy != null) for (file in files) {
            Files.deleteIfExists(File(legacy, file.name).toPath())
            Files.deleteIfExists(File(legacy, file.name + ".part").toPath())
        }
    }

    private fun installFile(file: Artifact, transfer: Transfer?) {
        val part = file.partial()
        val slice = file.slice
        fun reject(): Nothing {
            Files.deleteIfExists(part.toPath())
            throw DownloadError(DAMAGED_FILE)
        }
        val ready = if (slice == null) part else file.temporary()
        try {
            if (slice != null) {
                if (!valid(part, slice.length, slice.digest, transfer)) reject()
                val decoder = Inflater(true)
                try {
                    // A gzip member starts inside a continuous DEFLATE stream. For
                    // indexed ranges only, start on a byte-aligned block and drop
                    // all output that can depend on earlier history. The generator
                    // compares the resulting window to a full tar decode. The
                    // compressed range AND the exact output must match signed hashes.
                    var prefix = slice.prefixBytes
                    val window = prefix != 0
                    if (window) decoder.setDictionary(ByteArray(32 * 1024))
                    InflaterInputStream(part.inputStream(), decoder, 64 * 1024).use { input ->
                        FileOutputStream(ready).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var remaining = file.bytes
                            while (!window || remaining > 0) {
                                transfer?.checkActive()
                                val limit = if (window) minOf(buffer.size.toLong(), remaining + prefix).toInt()
                                    else buffer.size
                                val n = input.read(buffer, 0, limit)
                                if (n < 0) break
                                val drop = minOf(n, prefix)
                                prefix -= drop
                                if (n == 0 || n - drop > remaining) reject()
                                output.write(buffer, drop, n - drop)
                                remaining -= n - drop
                            }
                            if (prefix != 0 || remaining != 0L) reject()
                            if (!window && (!decoder.finished() || decoder.bytesRead != slice.length)) reject()
                            output.fd.sync()
                        }
                    }
                } catch (_: java.io.EOFException) {
                    reject()
                } catch (_: java.util.zip.ZipException) {
                    reject()
                } finally { decoder.end() }
            }
            if (!valid(ready, file.bytes, file.digest, transfer)) reject()
            transfer?.checkActive()
            if (!ready.setReadOnly()) throw DownloadError("无法将组件设为只读。")
            Files.move(ready.toPath(), file.target().toPath(), ATOMIC_MOVE)
            Files.deleteIfExists(part.toPath())
        } finally { Files.deleteIfExists(file.temporary().toPath()) }
    }

    @Synchronized private fun publish() {
        checked.clear()
        if (stage.list()?.toSet() != files.map { it.name }.toSet()) throw DownloadError("组件目录异常，请清除进度。")
        Files.move(stage.toPath(), installed.toPath(), ATOMIC_MOVE)
    }

    /** Read-only estimate for a not-yet-installed component. Files are installed sequentially. */
    fun cost(): InstallCost {
        var download = 0L
        var growth = 0L
        var peak = 0L
        for (file in files) {
            if (file.target().isFile && file.target().length() == file.bytes) continue
            val partial = file.partial().length().coerceIn(0, file.transferBytes)
            val remaining = file.transferBytes - partial
            if (file.url.isNotEmpty()) download += remaining
            peak = maxOf(peak, growth + remaining + if (file.slice != null) file.bytes else 0L)
            growth += file.bytes - partial
        }
        return InstallCost(download, growth, peak)
    }

    suspend fun install(transfer: Transfer, progress: suspend (Long, Boolean) -> Unit): Stored {
        // A pause can leave a complete but unverified file. If inspection
        // discards it, get a new quote and any vendor consent before fetching.
        val expectedDownload = if (transfer.fromFile) Long.MAX_VALUE else cost().download
        val saved = inspect(transfer)
        if (saved.ready) return saved
        val required = cost()
        if (required.download > expectedDownload) throw DownloadError(DAMAGED_FILE)
        ensureStage()
        val missing = files.filterNot { it.target().isFile }
        if (stage.availableDownloadBytes() < required.peak) throw DownloadError("存储空间不足，请清理后重试。")
        var completed = spec.transferBytes - missing.sumOf { it.transferBytes }
        for (file in missing) {
            transfer.checkActive()
            if (file.partial().length() < file.transferBytes)
                transfer.fetch(file, file.partial()) { progress(completed + it, false) }
            transfer.checkActive()
            completed += file.transferBytes
            progress(completed, true)
            transfer.checkActive()
            installFile(file, transfer)
        }
        transfer.checkActive()
        publish()
        return measure(true)
    }
}
