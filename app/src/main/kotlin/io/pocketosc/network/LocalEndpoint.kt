package io.pocketosc.network

import io.pocketosc.osc.OscSender
import java.net.InetSocketAddress

/** OSC and headset monitoring share address validation, never saved destinations. */
internal fun validPort(value: String) = value.length in 1..5 && value.all { it in '0'..'9' } &&
    value.toInt() in 1..65535

internal fun localAddress(host: String) = OscSender.parseAddress(host.trim()).also {
    require(it.isSiteLocalAddress || it.isLoopbackAddress)
}

internal fun localEndpoint(host: String, port: String): InetSocketAddress {
    require(validPort(port))
    return InetSocketAddress(localAddress(host), port.toInt())
}

internal fun localEndpointOrNull(host: String, port: String): InetSocketAddress? = try {
    localEndpoint(host, port)
} catch (_: IllegalArgumentException) { null }

internal fun pastedEndpoint(input: String) =
    localEndpointOrNull(input.substringBefore(':'), input.substringAfter(':', "").trim())
