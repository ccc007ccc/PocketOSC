package io.pocketfbt

import android.net.Network
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket

internal const val VRC_OSC_PORT = 9000

/** A VRChat HOST_INFO response can override its UDP port. Other transports are unusable here. */
internal fun vrchatOscPort(info: JSONObject): Int? {
    if (!info.optString("OSC_TRANSPORT", "UDP").orEmpty().equals("UDP", ignoreCase = true)) return null
    if (!info.has("OSC_PORT")) return VRC_OSC_PORT
    return (info.opt("OSC_PORT") as? Int)?.takeIf { it in 1..65535 }
}

/** Read only the small HOST_INFO response from the resolved LAN address. */
internal fun oscQueryPort(network: Network?, address: Inet4Address, queryPort: Int): Int? {
    if (!address.isSiteLocalAddress || queryPort !in 1..65535) return null
    return try {
        (network?.socketFactory?.createSocket() ?: Socket()).use { socket ->
            socket.soTimeout = 650
            socket.connect(InetSocketAddress(address, queryPort), 650)
            val host = address.hostAddress!! + ":" + queryPort
            socket.getOutputStream().write(("GET /?HOST_INFO HTTP/1.1\r\nHost: " + host +
                "\r\nConnection: close\r\nAccept: application/json\r\n\r\n").toByteArray(Charsets.US_ASCII))
            readOscQuery(socket.getInputStream().buffered())
        }
    } catch (_: IOException) { VRC_OSC_PORT }
    catch (_: JSONException) { VRC_OSC_PORT }
    catch (_: SecurityException) { null }
}

internal fun readOscQuery(input: BufferedInputStream): Int? {
    val end = System.nanoTime() + 1_000_000_000L
    if (!Regex("HTTP/1\\.[01] 200(?: .*)?").matches(input.httpLine(end))) return VRC_OSC_PORT
    var length = -1
    repeat(32) {
        val header = input.httpLine(end)
        if (header.isEmpty()) {
            // The VRChat OSCQuery server sends Content-Length.
            if (length !in 1..8192) return VRC_OSC_PORT
            val data = ByteArray(length)
            var offset = 0
            while (offset < length && System.nanoTime() < end) {
                val n = input.read(data, offset, length - offset)
                if (n < 0) break
                offset += n
            }
            return if (offset == length) vrchatOscPort(JSONObject(data.toString(Charsets.UTF_8))) else VRC_OSC_PORT
        }
        if (header.substringBefore(':').equals("Content-Length", ignoreCase = true))
            length = header.substringAfter(':').trim().toIntOrNull() ?: -1
    }
    return VRC_OSC_PORT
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
