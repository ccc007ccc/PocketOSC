package io.pocketfbt.pose

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal class DownloadError(message: String) : IOException(message)
internal data class Stored(val bytes: Long, val ready: Boolean)

/** One writer per model. The final filename only appears after the pinned digest matches. */
internal class ModelStore(
    private val dir: File,
    private val files: List<ModelFile>,
    private val connect: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpsURLConnection }
) {
    val total = files.sumOf { it.bytes }
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var paused = false

    private fun ModelFile.target() = File(dir, name)
    private fun ModelFile.partial() = File(dir, "$name.part")

    private fun ModelFile.valid(file: File): Boolean {
        if (file.length() != bytes) return false
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) } == sha256
    }

    fun inspect(): Stored {
        for (file in files) {
            val target = file.target()
            val part = file.partial()
            if (target.exists() && !file.valid(target)) Files.delete(target.toPath())
            if (target.exists() || part.length() > file.bytes) Files.deleteIfExists(part.toPath())
            else if (part.length() == file.bytes) {
                if (file.valid(part)) Files.move(part.toPath(), target.toPath(), ATOMIC_MOVE)
                else Files.delete(part.toPath())
            }
        }
        return stored()
    }

    fun stored() = Stored(files.sumOf { it.target().length() + it.partial().length() },
        files.all { it.target().length() == it.bytes })

    fun remove() {
        for (file in files) {
            Files.deleteIfExists(file.target().toPath())
            Files.deleteIfExists(file.partial().toPath())
        }
    }

    // Flag immediately. Closing a socket can block, so the caller disconnects it off the UI thread.
    fun pause(): HttpURLConnection? {
        paused = true
        return connection
    }

    private fun checkActive() {
        if (paused) throw InterruptedIOException()
    }

    suspend fun download(progress: suspend (bytes: Long, verifying: Boolean) -> Unit) {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw DownloadError("无法创建模型目录。")
        if (dir.usableSpace < total - stored().bytes) throw DownloadError("存储空间不足，请清理后重试。")
        var completed = files.filter { it.target().exists() }.sumOf { it.bytes }
        for (file in files) {
            if (file.target().exists()) continue
            checkActive()
            val part = file.partial()
            if (part.length() < file.bytes) transfer(file, part) { progress(completed + it, false) }
            checkActive()
            progress(completed + file.bytes, true)
            if (!file.valid(part)) {
                Files.deleteIfExists(part.toPath())
                throw DownloadError("文件校验失败，已清除损坏的文件，请重试。")
            }
            Files.move(part.toPath(), file.target().toPath(), ATOMIC_MOVE)
            completed += file.bytes
        }
    }

    private suspend fun transfer(file: ModelFile, part: File, progress: suspend (Long) -> Unit) {
        val offset = part.length()
        val http = connect(file.url)
        connection = http
        try {
            checkActive()
            http.connectTimeout = 15_000
            http.readTimeout = 25_000
            http.setRequestProperty("Accept-Encoding", "identity")
            if (offset > 0) http.setRequestProperty("Range", "bytes=$offset-")
            val start = when (val status = http.responseCode) {
                HttpURLConnection.HTTP_OK -> 0L // A server may ignore Range and send the full file.
                HttpURLConnection.HTTP_PARTIAL -> {
                    val range = "bytes $offset-${file.bytes - 1}/${file.bytes}"
                    if (http.getHeaderField("Content-Range") != range) throw DownloadError("下载范围异常，请重试。")
                    offset
                }
                416 -> {
                    Files.deleteIfExists(part.toPath())
                    throw DownloadError("下载进度已失效，请重新下载。")
                }
                else -> throw DownloadError("${http.url.host} 暂不可用（HTTP $status）。")
            }
            if (http.contentLengthLong >= 0 && http.contentLengthLong != file.bytes - start)
                throw DownloadError("文件大小与预期不符，请稍后重试。")
            checkActive()
            http.inputStream.use { input ->
                FileOutputStream(part, start > 0).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var received = start
                    var nextUpdate = 0L
                    progress(start)
                    while (true) {
                        checkActive()
                        val n = input.read(buffer)
                        if (n == -1) break
                        if (received + n > file.bytes) throw DownloadError("文件超出预期大小，已停止下载。")
                        output.write(buffer, 0, n)
                        received += n
                        val now = System.nanoTime()
                        if (now >= nextUpdate) {
                            progress(received)
                            nextUpdate = now + 100_000_000L
                        }
                    }
                    if (received != file.bytes) throw DownloadError("下载中断，可继续下载。")
                }
            }
        } finally {
            connection = null
            http.disconnect()
        }
    }
}
