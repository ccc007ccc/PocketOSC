package io.pocketosc.extensions

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.json.JSONArray
import org.json.JSONObject

/** Android's built-in JSON reader silently accepts duplicate keys and comments. One strict reader
 * is shared by packages, local state and indexes, including the Android and desktop test suites. */
internal fun extensionJson(bytes: ByteArray, length: Int = bytes.size): JSONObject {
    val text = bytes.decodeToString(endIndex = length, throwOnInvalidSequence = true)
    return JsonReader(text.reader()).use { json ->
        json.strictness = Strictness.STRICT
        var remaining = 80_000
        fun string(s: String): String {
            require(s.encodeToByteArray(throwOnInvalidSequence = true).size <= 256 * 1024)
            return s
        }
        fun value(depth: Int): Any {
            require(depth <= 24 && --remaining >= 0)
            return when (json.peek()) {
                JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                    json.beginObject()
                    while (json.hasNext()) {
                        val key = string(json.nextName())
                        require(!has(key))
                        put(key, value(depth + 1))
                    }
                    json.endObject()
                }
                JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                    json.beginArray()
                    while (json.hasNext()) put(value(depth + 1))
                    json.endArray()
                }
                JsonToken.STRING -> string(json.nextString())
                JsonToken.NUMBER -> {
                    val number = json.nextString().toLong()
                    if (number in Int.MIN_VALUE..Int.MAX_VALUE) number.toInt() else number
                }
                JsonToken.BOOLEAN -> json.nextBoolean()
                else -> error("Unsupported extension data")
            }
        }
        val result = value(0) as JSONObject
        require(json.peek() == JsonToken.END_DOCUMENT)
        result
    }
}
