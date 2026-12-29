package io.pocketosc.extensions

import io.pocketosc.network.readJsonResponse
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal interface ExtensionIndexTransport {
    suspend fun get(url: String, maxBytes: Int): JSONObject
}

/** Reads only public HTTPS JSON and never sends account credentials or follows redirects. */
internal class HttpsExtensionIndexTransport : ExtensionIndexTransport {
    override suspend fun get(url: String, maxBytes: Int): JSONObject = withContext(Dispatchers.IO) {
        val uri = URI(url)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawFragment == null) { "Extension index must use HTTPS" }
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "PocketOSC-extension-index")
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("Extension index returned HTTP $status")
            val context = currentCoroutineContext()
            connection.readJsonResponse(maxBytes) { context.ensureActive() }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 12_000
    }
}
