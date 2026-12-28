package io.pocketosc.updates

import io.pocketosc.online.OnlineException
import io.pocketosc.online.parseResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume

private const val API = "https://api.github.com/repos/ccc007ccc/PocketOSC/releases/latest"
private const val LATEST = "$REPOSITORY/releases/latest"
private const val MAX_BYTES = 512 * 1024

/** Explicit checks only. Both anonymous GET requests share one deadline. */
internal class ReleaseCheck(
    private val timeoutMs: Long = 12_000L,
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    suspend fun check(installed: String): Release = withTimeoutOrNull(timeoutMs) {
        request(installed)
    } ?: Release(ReleaseStatus.TIMEOUT)

    private suspend fun request(installed: String): Release = suspendCancellableCoroutine { waiting ->
        val active = AtomicReference<HttpURLConnection?>()
        fun disconnect(connection: HttpURLConnection) {
            try { connection.disconnect() } catch (_: Exception) { /* Best effort. */ }
        }
        waiting.invokeOnCancellation {
            // Closing a TLS connection can block. Keep it off the main thread even on dismissal.
            active.getAndSet(null)?.let { Dispatchers.IO.dispatch(EmptyCoroutineContext) { disconnect(it) } }
        }
        Dispatchers.IO.dispatch(EmptyCoroutineContext) {
            fun fetch(api: Boolean): Release {
                waiting.context.ensureActive()
                val connection = open(URL(if (api) API else LATEST))
                active.set(connection)
                try {
                    waiting.context.ensureActive()
                    connection.requestMethod = "GET"
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.allowUserInteraction = false
                    connection.connectTimeout = 5_000
                    connection.readTimeout = 7_000
                    connection.setRequestProperty("User-Agent", "PocketOSC")
                    connection.setRequestProperty("Accept", if (api) "application/vnd.github+json" else "text/html")
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    return when (connection.responseCode) {
                        200 -> if (api) decode(installed, connection) { waiting.context.ensureActive() }
                            else Release(ReleaseStatus.INVALID)
                        302 -> if (!api) Release.fromLocation(installed, connection.getHeaderField("Location"))
                            else Release(ReleaseStatus.INVALID)
                        403, 429 -> Release(ReleaseStatus.LIMITED)
                        404 -> Release(ReleaseStatus.UNPUBLISHED)
                        408, 504 -> Release(ReleaseStatus.TIMEOUT)
                        else -> Release(ReleaseStatus.NETWORK)
                    }
                } finally {
                    active.getAndSet(null)?.let(::disconnect)
                }
            }
            val result = try {
                val first = fetch(api = true)
                if (first.status == ReleaseStatus.LIMITED) fetch(api = false) else first
            } catch (_: CancellationException) {
                return@dispatch
            } catch (_: SocketTimeoutException) {
                Release(ReleaseStatus.TIMEOUT)
            } catch (_: OnlineException) {
                Release(ReleaseStatus.INVALID)
            } catch (_: Exception) {
                Release(ReleaseStatus.NETWORK)
            }
            if (waiting.isActive) waiting.resume(result)
        }
    }

    private fun decode(installed: String, connection: HttpURLConnection, checkActive: () -> Unit): Release {
        val size = connection.contentLengthLong
        if (size > MAX_BYTES) return Release(ReleaseStatus.INVALID)
        val bytes = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count == -1) break
                if (count == 0 || count > MAX_BYTES - bytes.size()) return Release(ReleaseStatus.INVALID)
                bytes.write(buffer, 0, count)
            }
        }
        if (size >= 0 && size != bytes.size().toLong()) return Release(ReleaseStatus.INVALID)
        checkActive()
        return Release.fromApi(installed, parseResponse(bytes.toByteArray()))
    }
}
