package io.pocketfbt.translation

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal const val MUTE_ADDRESS = "/avatar/parameters/MuteSelf"
internal const val AVATAR_ADDRESS = "/avatar/change"
private const val MAX_PACKET = 8192
internal enum class MicSignal { MUTED, OPEN, AVATAR_CHANGED }

/** A malformed or scheduled bundle never applies a partial change. */
internal fun micSignals(bytes: ByteArray, length: Int): List<MicSignal> {
    if (length !in 4..minOf(MAX_PACKET, bytes.size) || length % 4 != 0) return emptyList()
    val signals = ArrayList<MicSignal>()
    return if (parseMicFrame(ByteBuffer.wrap(bytes, 0, length).slice(), 0, signals)) signals else emptyList()
}

private fun parseMicFrame(buf: ByteBuffer, depth: Int, signals: MutableList<MicSignal>): Boolean {
    val address = buf.oscString(256) ?: return false
    when (address) {
        "#bundle" -> {
            if (depth == 3 || buf.remaining() < 8 || buf.long != 1L) return false
            var count = 0
            while (buf.hasRemaining()) {
                if (buf.remaining() < 4 || ++count > 64) return false
                val size = buf.int
                if (size !in 4..buf.remaining() || size % 4 != 0) return false
                val entry = buf.slice().apply { limit(size) }
                if (!parseMicFrame(entry, depth + 1, signals)) return false
                buf.position(buf.position() + size)
            }
        }
        MUTE_ADDRESS -> {
            val type = buf.oscString(4)
            if (buf.hasRemaining()) return false
            signals.add(when (type) {
                ",T" -> MicSignal.MUTED
                ",F" -> MicSignal.OPEN
                else -> return false
            })
        }
        AVATAR_ADDRESS -> {
            if (buf.oscString(4) != ",s" || buf.oscString(256).isNullOrEmpty() || buf.hasRemaining()) return false
            signals.add(MicSignal.AVATAR_CHANGED)
        }
        else -> return address.startsWith('/')
    }
    return true
}

private fun ByteBuffer.oscString(max: Int): String? {
    val start = position()
    while (hasRemaining() && position() - start <= max) {
        val c = get().toInt()
        if (c == 0) {
            val length = position() - start - 1
            while (position() % 4 != 0) if (!hasRemaining() || get().toInt() != 0) return null
            return String(array(), arrayOffset() + start, length, Charsets.US_ASCII)
        }
        if (c !in 0x20..0x7e) return null
    }
    return null
}

/** Advertise a writable /avatar tree and receive status only from the selected game IP. */
internal class MicOscReceiver private constructor(
    private val bind: Inet4Address,
    private val peer: Inet4Address,
    private val udp: DatagramSocket,
    private val tcp: ServerSocket,
    private val signal: (List<MicSignal>, Long) -> Unit,
    private val failed: () -> Unit,
) : AutoCloseable {
    val udpPort get() = udp.localPort
    val queryPort get() = tcp.localPort
    private val closed = AtomicBoolean()
    @Volatile private var client: Socket? = null

    init {
        receiverThread("PocketOSC-mic-udp") { receive() }
        receiverThread("PocketOSC-mic-query") { while (!closed.get()) serve(tcp.accept()) }
    }

    private fun receiverThread(name: String, action: () -> Unit) = thread(isDaemon = true, name = name) {
        try { action() } catch (_: IOException) { if (!closed.get()) failed() }
        catch (_: SecurityException) { if (!closed.get()) failed() }
    }

    private fun receive() {
        val bytes = ByteArray(MAX_PACKET + 1)
        val packet = DatagramPacket(bytes, bytes.size)
        while (!closed.get()) {
            packet.length = bytes.size
            udp.receive(packet)
            if (packet.address != peer) continue
            val events = micSignals(bytes, packet.length)
            if (events.isNotEmpty() && !closed.get()) signal(events, System.nanoTime())
        }
    }

    private fun serve(socket: Socket) = socket.use {
        if (closed.get() || socket.inetAddress != peer) return@use
        client = socket
        try {
            if (closed.get()) return@use
            socket.soTimeout = 500
            val input = socket.getInputStream().buffered()
            val expires = System.nanoTime() + 1_000_000_000L
            val header = StringBuilder()
            while (header.length < 4096 && System.nanoTime() < expires) {
                val value = input.read()
                if (value < 0 || value !in 0x09..0x7e) return@use
                header.append(value.toChar())
                if (header.endsWith("\r\n\r\n")) break
            }
            if (!header.endsWith("\r\n\r\n")) return@use
            val request = header.toString().substringBefore("\r\n").split(' ')
            if (request.size != 3 || request[0] != "GET" || request[2] !in listOf("HTTP/1.0", "HTTP/1.1")) return@use
            val body = description(request[1])
            val status = if (body == null) "404 Not Found" else "200 OK"
            val payload = body.orEmpty().toByteArray(Charsets.UTF_8)
            socket.getOutputStream().apply {
                write(("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: " + payload.size +
                    "\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                write(payload)
                flush()
            }
        } catch (_: IOException) {
            // A failed individual query does not end the probe.
        } finally { client = null }
    }

    private fun description(path: String): String? {
        if (path.substringAfter('?', "") == "HOST_INFO" && path.startsWith('/')) {
            val address = bind.hostAddress
            return """{"NAME":"PocketOSC Mic Check","OSC_IP":"$address","OSC_PORT":$udpPort,"OSC_TRANSPORT":"UDP","EXTENSIONS":{"ACCESS":true}}"""
        }
        val mute = """{"FULL_PATH":"$MUTE_ADDRESS","ACCESS":2,"TYPE":"T"}"""
        val change = """{"FULL_PATH":"$AVATAR_ADDRESS","ACCESS":2,"TYPE":"s"}"""
        val parameters = """{"FULL_PATH":"/avatar/parameters","ACCESS":0,"CONTENTS":{"MuteSelf":$mute}}"""
        val avatar = """{"FULL_PATH":"/avatar","ACCESS":2,"CONTENTS":{"change":$change,"parameters":$parameters}}"""
        return when (path) {
            "/" -> """{"FULL_PATH":"/","ACCESS":0,"CONTENTS":{"avatar":$avatar}}"""
            "/avatar", "/avatar/" -> avatar
            "/avatar?ACCESS", "$MUTE_ADDRESS?ACCESS", "$AVATAR_ADDRESS?ACCESS" -> """{"ACCESS":2}"""
            "/avatar/parameters" -> parameters
            AVATAR_ADDRESS -> change
            MUTE_ADDRESS -> mute
            else -> null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        udp.close()
        runCatching { tcp.close() }
        runCatching { client?.close() }
    }

    companion object {
        fun open(bind: Inet4Address, peer: Inet4Address, signal: (List<MicSignal>, Long) -> Unit, failed: () -> Unit): MicOscReceiver {
            val udp = DatagramSocket(null)
            val tcp = ServerSocket()
            try {
                udp.bind(InetSocketAddress(bind, 0))
                tcp.bind(InetSocketAddress(bind, 0), 4)
                return MicOscReceiver(bind, peer, udp, tcp, signal, failed)
            } catch (e: Exception) {
                udp.close()
                runCatching { tcp.close() }
                throw e
            }
        }
    }
}
