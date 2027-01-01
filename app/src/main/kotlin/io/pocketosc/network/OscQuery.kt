package io.pocketosc.network

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import org.json.JSONException
import org.json.JSONObject

internal const val VRC_OSC_PORT = 9000
private const val MUTE_PATH = "/avatar/parameters/MuteSelf"
private const val AVATAR_FACE_PATH = "/avatar/avatarfullfacetracking"

/** A VRChat HOST_INFO response can override its UDP port. Other transports are unusable here. */
internal fun vrchatOscPort(info: JSONObject): Int? {
    if (!info.optString("OSC_TRANSPORT", "UDP").orEmpty().equals("UDP", ignoreCase = true)) return null
    if (!info.has("OSC_PORT")) return VRC_OSC_PORT
    return (info.opt("OSC_PORT") as? Int)?.takeIf { it in 1..65535 }
}

/** Read only the small HOST_INFO response from the resolved LAN address. */
internal fun oscQueryPort(address: Inet4Address, queryPort: Int, bind: (Socket) -> Unit): Int? {
    if (!address.isSiteLocalAddress || queryPort !in 1..65535) return null
    return try {
        val info = readQuery(address, queryPort, "/?HOST_INFO", bind) ?: return VRC_OSC_PORT
        vrchatOscPort(info)
    } catch (_: IOException) { VRC_OSC_PORT }
    catch (_: JSONException) { VRC_OSC_PORT }
    catch (_: SecurityException) { null }
}

/** VRChat may report TYPE T for both states. Only an actual boolean VALUE is authoritative. */
private fun booleanValue(node: JSONObject, path: String): Boolean? {
    if (node.has("FULL_PATH") && node.optString("FULL_PATH") != path) return null
    return node.optJSONArray("VALUE")?.takeIf { it.length() == 1 }?.opt(0) as? Boolean
}

internal fun gameMuted(node: JSONObject): Boolean? = booleanValue(node, MUTE_PATH)

/** Read only the descriptor capability, never the avatar ID, parameters or identity. */
internal fun queryAvatarFace(address: Inet4Address, port: Int, bind: (Socket) -> Unit): Boolean? = try {
    readQuery(address, port, "$AVATAR_FACE_PATH?VALUE", bind)?.let { booleanValue(it, AVATAR_FACE_PATH) }
} catch (_: IOException) { null }
catch (_: JSONException) { null }
catch (_: SecurityException) { null }

internal fun queryGameMuted(address: Inet4Address, port: Int, bind: (Socket) -> Unit): Boolean? = try {
    readQuery(address, port, "$MUTE_PATH?VALUE", bind)?.let(::gameMuted)
} catch (_: IOException) { null }
catch (_: JSONException) { null }
catch (_: SecurityException) { null }

/** A bounded JSON GET to an already resolved OSCQuery endpoint. No redirects. */
private fun readQuery(address: Inet4Address, port: Int, path: String, bind: (Socket) -> Unit): JSONObject? {
    return Socket().use { socket ->
        bind(socket)
        socket.soTimeout = 650
        socket.connect(InetSocketAddress(address, port), 650)
        val host = address.hostAddress.orEmpty() + ":" + port
        socket.getOutputStream().write(("GET $path HTTP/1.1\r\nHost: " + host +
            "\r\nConnection: close\r\nAccept: application/json\r\n\r\n").toByteArray(Charsets.US_ASCII))
        readOscNode(socket.getInputStream().buffered())
    }
}

internal fun readOscNode(input: BufferedInputStream): JSONObject? {
    val end = System.nanoTime() + 1_000_000_000L
    if (!Regex("HTTP/1\\.[01] 200(?: .*)?").matches(input.httpLine(end))) return null
    var length = -1
    repeat(32) {
        val header = input.httpLine(end)
        if (header.isEmpty()) {
            // The VRChat OSCQuery server sends Content-Length.
            if (length !in 1..8192) return null
            val data = ByteArray(length)
            var offset = 0
            while (offset < length && System.nanoTime() < end) {
                val n = input.read(data, offset, length - offset)
                if (n < 0) break
                offset += n
            }
            return if (offset == length) JSONObject(data.toString(Charsets.UTF_8)) else null
        }
        if (header.substringBefore(':').equals("Content-Length", ignoreCase = true))
            length = header.substringAfter(':').trim().toIntOrNull() ?: -1
    }
    return null
}

private fun BufferedInputStream.httpLine(end: Long): String {
    val line = ByteArrayOutputStream()
    while (line.size() < 2048 && System.nanoTime() < end) {
        val next = read()
        if (next == -1) break
        if (next == '\n'.code) return line.toString("US-ASCII").trimEnd('\r')
        line.write(next)
    }
    throw IOException("Incomplete OSCQuery response")
}
