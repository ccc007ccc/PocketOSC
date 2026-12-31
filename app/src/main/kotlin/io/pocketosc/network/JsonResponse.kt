package io.pocketosc.network

import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection

/** Never attach a parser exception. It can quote private text from the response. */
internal class InvalidJsonResponse(val incomplete: Boolean = false) : Exception()

private class ResponseBuffer : ByteArrayOutputStream(8192) {
    fun decode(parse: (ByteArray, Int) -> JSONObject) = parse(buf, count)
    override fun close() { buf.fill(0) }
}

/** The caller owns the HTTP status, credentials, cancellation and error wording. */
internal fun HttpURLConnection.readJsonResponse(limit: Int, parse: (ByteArray, Int) -> JSONObject = ::decodeJsonObject,
                                               errorBody: Boolean = false, checkActive: () -> Unit): JSONObject {
    val size = contentLengthLong
    if (size > limit) throw InvalidJsonResponse()
    return ResponseBuffer().use { body ->
        val buffer = ByteArray(8192)
        try {
            checkActive()
            val stream = if (errorBody) errorStream ?: throw InvalidJsonResponse() else inputStream
            stream.use { input ->
                while (true) {
                    checkActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    if (count == 0 || count > limit - body.size()) throw InvalidJsonResponse()
                    body.write(buffer, 0, count)
                }
            }
        } finally {
            buffer.fill(0)
        }
        if (size >= 0 && body.size().toLong() != size) throw InvalidJsonResponse(incomplete = true)
        checkActive()
        body.decode(parse)
    }
}

/** Android's recursive JSON reader accepts comments and single quotes. Limit nesting
 * before decoding and accept one UTF-8 object without trailing input. */
internal fun decodeJsonObject(bytes: ByteArray, length: Int = bytes.size): JSONObject {
    fun invalid(): Nothing = throw InvalidJsonResponse()
    try {
        val value = bytes.decodeToString(endIndex = length, throwOnInvalidSequence = true)
        var depth = 0
        var quoted = false
        var escape = false
        for (ch in value) {
            if (quoted) {
                if (escape) escape = false
                else if (ch == '\\') escape = true
                else if (ch == '"') quoted = false
            } else when (ch) {
                '"' -> quoted = true
                '[', '{' -> if (++depth > 48) invalid()
                ']', '}' -> if (--depth < 0) invalid()
                '\u0000', '\'', '#', '/' -> invalid()
            }
        }
        if (depth != 0 || quoted || value.trimStart().firstOrNull() != '{') invalid()
        val reader = JSONTokener(value)
        val root = reader.nextValue() as? JSONObject ?: invalid()
        if (reader.nextClean() != '\u0000') invalid()
        return root
    } catch (_: Exception) {
        invalid()
    }
}
