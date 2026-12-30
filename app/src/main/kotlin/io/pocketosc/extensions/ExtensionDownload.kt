package io.pocketosc.extensions

import io.pocketosc.components.DownloadError
import io.pocketosc.network.InvalidJsonResponse
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

internal class ExtensionHttpError(val status: Int) : IOException("Extension HTTP $status")

/** Re-issue just the failed GET. A malformed document, TLS failure or cancellation is final. */
internal suspend fun <T> retryExtensionGet(mayRetry: () -> Boolean = { true }, get: suspend () -> T): T {
    try {
        return get()
    } catch (failure: Exception) {
        val temporary = when (failure) {
            is SocketTimeoutException, is SocketException, is UnknownHostException, is EOFException -> true
            is InvalidJsonResponse -> failure.incomplete
            is DownloadError -> failure.retryable
            is ExtensionHttpError -> failure.status in setOf(408, 500, 502, 503, 504)
            else -> false
        }
        if (!temporary || !mayRetry()) throw failure
    }
    delay(400)
    return get()
}

/** Called on the install controller's IO dispatcher. Staging verifies the actual byte count and digest. */
internal class ExtensionDownload(
    private val connect: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpsURLConnection },
) {
    suspend fun <T> read(entry: ExtensionIndexEntry, consume: (InputStream) -> T): T {
        require(entry.channel != ExtensionIndexChannel.ARCHIVED)
        return suspendCancellableCoroutine { continuation ->
            val active = AtomicReference<HttpURLConnection>()
            fun disconnect() {
                active.getAndSet(null)?.disconnect()
            }
            continuation.invokeOnCancellation { disconnect() }
            continuation.resumeWith(runCatching {
                var target = URI(entry.downloadUrl)
                for (hop in 0..MAX_REDIRECTS) {
                    continuation.context.ensureActive()
                    val connection = connect(target)
                    active.set(connection)
                    try {
                        continuation.context.ensureActive()
                        connection.connectTimeout = 8_000
                        connection.readTimeout = 30_000
                        connection.instanceFollowRedirects = false
                        connection.useCaches = false
                        connection.setRequestProperty("User-Agent", "PocketOSC-extension-client")
                        connection.setRequestProperty("Accept-Encoding", "identity")
                        val status = connection.responseCode
                        continuation.context.ensureActive()
                        when (status) {
                            HttpURLConnection.HTTP_OK -> {
                                val length = connection.contentLengthLong
                                if (length != -1L && length != entry.sizeBytes)
                                    throw IOException("Incorrect extension package size")
                                if (connection.contentEncoding?.equals("identity", ignoreCase = true) == false)
                                    throw IOException("Unexpected extension package encoding")
                                return@runCatching connection.inputStream.use(consume)
                            }
                            301, 302, 303, 307, 308 -> {
                                if (hop == MAX_REDIRECTS) break
                                target = redirect(target, connection.getHeaderField("Location"))
                            }
                            else -> throw ExtensionHttpError(status)
                        }
                    } finally {
                        disconnect()
                    }
                }
                throw IOException("Extension package redirect limit reached")
            })
        }
    }

    // Release hosts can issue temporary signed CDN URLs. Never persist the redirect or log its query.
    private fun redirect(base: URI, location: String?): URI {
        if (location.isNullOrBlank()) throw IOException("Missing extension package location")
        val target = try {
            base.resolve(location)
        } catch (_: IllegalArgumentException) {
            throw IOException("Invalid extension package location")
        }
        if (!validHttpsUrl(target.toString(), query = true)) throw IOException("Invalid extension package location")
        return target
    }

    private companion object {
        const val MAX_REDIRECTS = 5
    }
}
