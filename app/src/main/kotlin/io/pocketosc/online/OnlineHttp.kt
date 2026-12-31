package io.pocketosc.online

import io.pocketosc.network.readJsonResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpRetryException
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import kotlin.coroutines.EmptyCoroutineContext

/** One HTTPS request. No redirects, retries, custom trust settings, cookies or request logging. */
internal class OnlineHttp(
    private val timeoutMs: Long = 12_000L,
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    suspend fun execute(request: OnlineRequest, auth: OnlineAuthorization): JSONObject {
        val attempt = currentCoroutineContext()[OnlineAttempt] ?: OnlineAttempt()
        return withTimeoutOrNull(timeoutMs) { send(request, auth, attempt) } ?: attempt.timedOut()
    }

    private suspend fun send(request: OnlineRequest, auth: OnlineAuthorization, attempt: OnlineAttempt): JSONObject =
        suspendCancellableCoroutine { continuation ->
            val active = AtomicReference<HttpsURLConnection?>()
            continuation.invokeOnCancellation {
                // disconnect() can block, especially on an interrupted TLS handshake. Never do it on the UI.
                active.getAndSet(null)?.let { connection ->
                    Dispatchers.IO.dispatch(EmptyCoroutineContext) { close(connection) }
                }
            }
            // The worker owns the body until its last write, including when the caller is already cancelled.
            Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                val result = try {
                    continuation.context.ensureActive()
                    val url = URL(request.url)
                    if (url.protocol != "https" || url.userInfo != null) failOnline(OnlineError.INVALID_BASE_URL)
                    val connection = open(url)
                    active.set(connection)
                    Result.success(exchange(connection, request, auth, attempt) { continuation.context.ensureActive() })
                } catch (e: Exception) {
                    // Do not pass library exceptions, response bodies or Location headers to the caller.
                    Result.failure(when (e) {
                        is OnlineException -> e
                        is HttpRetryException -> statusError(e.responseCode())
                        is SocketTimeoutException -> OnlineException(OnlineError.TIMEOUT)
                        is SSLException -> OnlineException(OnlineError.TLS)
                        else -> OnlineException(OnlineError.NETWORK)
                    })
                } finally {
                    request.payload?.fill(0)
                    active.getAndSet(null)?.let(::close)
                }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        }

    private fun close(connection: HttpsURLConnection) {
        try { connection.disconnect() } catch (_: Exception) { /* No recovery or logging. */ }
    }

    private fun exchange(
        connection: HttpsURLConnection,
        request: OnlineRequest,
        auth: OnlineAuthorization,
        attempt: OnlineAttempt,
        checkActive: () -> Unit,
    ): JSONObject {
        checkActive()
        connection.instanceFollowRedirects = false
        connection.allowUserInteraction = false
        connection.useCaches = false
        connection.connectTimeout = 6_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("User-Agent", "PocketOSC")
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("Cache-Control", "no-store")
        auth.applyTo(connection)
        request.payload?.let { payload ->
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", request.contentType)
            connection.setFixedLengthStreamingMode(payload.size)
            checkActive()
            connection.outputStream.use { output ->
                var offset = 0
                while (offset < payload.size) {
                    checkActive()
                    val count = minOf(16_384, payload.size - offset)
                    output.write(payload, offset, count)
                    offset += count
                }
            }
        }
        checkActive()
        val status = connection.responseCode
        if (status == 200) return onlineResponse { connection.readJsonResponse(request.responseLimit, checkActive = checkActive) }
        val failure = statusError(status)
        if (!failure.temporary) attempt.rejected = failure
        if (status == 400 && request.dashScopeAsr != null) {
            // Never turn an unreadable 400 into a network failure (which would retry a paid request).
            val empty = try {
                connection.readJsonResponse(8_192, errorBody = true, checkActive = checkActive).isEmptyDashScopeAudio()
            } catch (_: Exception) {
                checkActive()
                false
            }
            if (empty) throw OnlineException(OnlineError.NO_SPEECH, status)
        }
        throw failure
    }

    private fun statusError(status: Int): OnlineException {
        val reason = when (status) {
            in 300..399 -> OnlineError.REDIRECT
            400, 415, 422 -> OnlineError.PARAMETERS
            401, 403 -> OnlineError.AUTH
            402 -> OnlineError.PAYMENT
            404, 405 -> OnlineError.NOT_FOUND
            408, 504 -> OnlineError.TIMEOUT
            413 -> OnlineError.TOO_LARGE
            429 -> OnlineError.RATE_LIMIT
            in 400..499 -> OnlineError.REJECTED
            in 500..599 -> OnlineError.SERVER
            else -> OnlineError.UNEXPECTED_RESPONSE
        }
        return OnlineException(reason, status.takeIf { it in 100..599 })
    }
}
