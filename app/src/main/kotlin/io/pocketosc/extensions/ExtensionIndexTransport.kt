package io.pocketosc.extensions

import io.pocketosc.network.readJsonResponse
import io.pocketosc.network.InvalidJsonResponse
import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.delay
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class IndexRevision(val etag: String = "", val modified: String = "") {
    init {
        require(listOf(etag, modified).all { it.length <= 512 && it.all { char -> char.code in 32..126 } })
    }
    val known get() = etag.isNotEmpty() || modified.isNotEmpty()
}

internal data class IndexDocument(val body: JSONObject?, val revision: IndexRevision = IndexRevision())

internal fun interface ExtensionIndexTransport {
    suspend fun get(url: String, maxBytes: Int, previous: IndexRevision): IndexDocument
}

private class IndexHttpError(val status: Int) : IOException("Catalog HTTP $status")

/** Re-issue just the failed GET. A malformed document, TLS failure or cancellation is final. */
internal suspend fun <T> readCatalogDocument(get: suspend () -> T): T {
    try {
        return get()
    } catch (failure: Exception) {
        val temporary = when (failure) {
            is SocketTimeoutException, is SocketException, is UnknownHostException, is EOFException -> true
            is InvalidJsonResponse -> failure.incomplete
            is IndexHttpError -> failure.status in setOf(408, 500, 502, 503, 504)
            else -> false
        }
        if (!temporary) throw failure
    }
    delay(400)
    return get()
}

/** Read public HTTPS JSON without following redirects. A 304 is meaningful only for a specific cached document. */
internal class HttpsExtensionIndexTransport : ExtensionIndexTransport {
    override suspend fun get(url: String, maxBytes: Int, previous: IndexRevision): IndexDocument =
        withContext(Dispatchers.IO) { readCatalogDocument { fetch(url, maxBytes, previous) } }

    private suspend fun fetch(url: String, maxBytes: Int, previous: IndexRevision): IndexDocument {
        require(validHttpsUrl(url))
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { connection.disconnect() }
            continuation.resumeWith(runCatching {
                try {
                    connection.connectTimeout = 8_000
                    connection.readTimeout = 12_000
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("User-Agent", "PocketOSC-extension-index")
                    if (previous.etag.isNotEmpty()) connection.setRequestProperty("If-None-Match", previous.etag)
                    if (previous.modified.isNotEmpty()) connection.setRequestProperty("If-Modified-Since", previous.modified)
                    continuation.context.ensureActive()
                    when (val status = connection.responseCode) {
                        HttpURLConnection.HTTP_OK -> {
                            val revision = IndexRevision(connection.getHeaderField("ETag").orEmpty(),
                                connection.getHeaderField("Last-Modified").orEmpty())
                            IndexDocument(connection.readJsonResponse(maxBytes, ::extensionJson) { continuation.context.ensureActive() }, revision)
                        }
                        HttpURLConnection.HTTP_NOT_MODIFIED -> {
                            require(previous.known)
                            IndexDocument(null, previous)
                        }
                        else -> throw IndexHttpError(status)
                    }
                } finally {
                    connection.disconnect()
                }
            })
        }
    }
}
