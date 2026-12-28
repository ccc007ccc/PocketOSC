package io.pocketosc.components

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import javax.net.ssl.HttpsURLConnection

internal class DownloadError(message: String, val retryable: Boolean = false) : IOException(message)

/** Exactly one writer. The transport knows nothing about installation, inference, or models. */
internal class Transfer(private val connect: (String) -> HttpURLConnection = {
    URL(it).openConnection() as HttpsURLConnection
}) {
    private var local: EngineInput? = null
    constructor(input: EngineInput) : this() { local = input }
    val fromFile get() = local != null

    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var stopped = false

    // The caller closes the returned socket off the owner thread.
    fun stop(): HttpURLConnection? {
        stopped = true
        return connection
    }

    fun checkActive() {
        if (stopped) throw InterruptedIOException()
    }

    suspend fun fetch(file: Artifact, part: File, progress: suspend (Long) -> Unit) {
        checkActive()
        local?.let { return it.copy(file, part, this, progress) }
        check(file.url.isNotEmpty()) { "This runtime needs the matching file" }
        val offset = part.length()
        val length = file.transferBytes
        require(offset in 0 until length)
        val first = file.slice?.offset ?: 0L
        val last = first + length - 1
        val total = file.slice?.archiveSize ?: length
        val http = connect(file.url)
        connection = http
        try {
            checkActive()
            http.connectTimeout = 15_000
            http.readTimeout = 25_000
            http.useCaches = false
            http.setRequestProperty("Accept-Encoding", "identity")
            if (file.slice != null) http.setRequestProperty("Range", "bytes=${first + offset}-$last")
            else if (offset > 0) http.setRequestProperty("Range", "bytes=$offset-")
            val status = http.responseCode
            if (http.url.protocol != "https") throw DownloadError("下载地址不安全，已停止。")
            if (status in 200..299 && http.contentEncoding?.equals("identity", ignoreCase = true) == false)
                throw DownloadError("下载范围异常，请重试。")
            val start = when (status) {
                HttpURLConnection.HTTP_OK -> {
                    if (file.slice != null) throw DownloadError("下载源不支持分段读取，请更换网络后重试。")
                    0L // A direct file may ignore Range. Overwrite only after validating headers.
                }
                HttpURLConnection.HTTP_PARTIAL -> {
                    if (http.getHeaderField("Content-Range") != "bytes ${first + offset}-$last/$total")
                        throw DownloadError("下载范围异常，请重试。")
                    offset
                }
                416 -> {
                    if (offset > 0) Files.deleteIfExists(part.toPath())
                    throw DownloadError("下载进度已失效，请重新下载。", offset > 0)
                }
                else -> throw DownloadError("${http.url.host} 暂不可用（HTTP $status）。",
                    status == 408 || status == 429 || status in 500..599)
            }
            if (http.contentLengthLong >= 0 && http.contentLengthLong != length - start)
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
                        checkActive()
                        if (n == -1) break
                        if (n > length - received) throw DownloadError("文件超出预期大小，已停止下载。")
                        output.write(buffer, 0, n)
                        received += n
                        val now = System.nanoTime()
                        if (now >= nextUpdate) {
                            progress(received)
                            nextUpdate = now + 100_000_000L
                        }
                    }
                    if (received != length) throw DownloadError("下载中断，可继续下载。", true)
                    output.fd.sync()
                }
            }
        } finally {
            connection = null
            http.disconnect()
        }
    }
}
