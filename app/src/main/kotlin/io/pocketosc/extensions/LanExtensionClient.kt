package io.pocketosc.extensions

import android.net.ConnectivityManager
import io.pocketosc.network.bindLan
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Plain TCP extension transport for a peer explicitly selected from the LAN discovery list. */
internal class LanExtensionClient(
    private val host: LanExtensionHost,
    private val connectivity: ConnectivityManager? = null,
) : ExtensionEngine {
    private val socketLock = Any()
    private val sockets = mutableSetOf<Socket>()
    private var closed = false

    // SO_TIMEOUT alone cannot interrupt a blocked read/write on coroutine cancellation.
    // Register the socket before connect and close that request, never the entire client.
    private suspend fun <T> io(socket: Socket, block: () -> T): T = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { disconnect(socket) }
            if (continuation.isActive) continuation.resumeWith(runCatching(block))
        }
    }

    override suspend fun open(request: RecognitionRequest): RecognitionSession {
        val socket = Socket()
        try {
            val streams = io(socket) {
                val streams = connect(socket)
                streams.send(ExtensionServiceProtocol.OPEN_RECOGNITION, encode {
                    LanExtensionWire.writeNullableString(this, request.language, 64)
                    require(request.hints.size <= 64)
                    writeInt(request.hints.size)
                    request.hints.forEach { LanExtensionWire.writeString(this, it, 1024) }
                })
                streams
            }
            return Session(socket, streams)
        } catch (error: Throwable) {
            disconnect(socket)
            throw error
        }
    }

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        val socket = Socket()
        return try {
            io(socket) {
                val streams = connect(socket)
                streams.send(ExtensionServiceProtocol.TRANSLATE, encode {
                    LanExtensionWire.writeString(this, request.text, MAX_TEXT_CHARS)
                    LanExtensionWire.writeNullableString(this, request.sourceLanguage, 64)
                    LanExtensionWire.writeString(this, request.targetLanguage, 64)
                })
                val packet = streams.read()
                when (packet.type()) {
                    ExtensionServiceProtocol.EVENT_TRANSLATION_RESULT -> {
                        val input = DataInputStream(ByteArrayInputStream(packet.payload()))
                        val text = LanExtensionWire.readString(input, MAX_TEXT_CHARS)
                        val source = LanExtensionWire.readNullableString(input, 64)
                        val target = LanExtensionWire.readString(input, 64)
                        if (input.available() != 0 || !target.equals(request.targetLanguage, true) || text.isBlank())
                            throw ExtensionUnavailableException()
                        TranslationResult(text, source, target)
                    }
                    ExtensionServiceProtocol.EVENT_ERROR -> throw remoteFailure(packet.payload())
                    else -> throw IOException("Unexpected extension response")
                }
            }
        } finally {
            disconnect(socket)
        }
    }

    override fun close() {
        val active = synchronized(socketLock) {
            if (closed) return
            closed = true
            sockets.toList().also { sockets.clear() }
        }
        active.forEach { runCatching { it.close() } }
    }

    private fun connect(socket: Socket): Streams {
        synchronized(socketLock) {
            check(!closed && !socket.isClosed) { "Extension client is closed" }
            sockets.add(socket)
        }
        socket.tcpNoDelay = true
        socket.keepAlive = true
        connectivity.bindLan(host.network, host.endpoint.address as Inet4Address) { it.bindSocket(socket) }
        socket.connect(host.endpoint, CONNECT_TIMEOUT_MS)
        socket.soTimeout = RESPONSE_TIMEOUT_MS
        return Streams(socket, host.manifest.apiVersion).also { it.handshake(host.manifest.id) }
    }

    private fun disconnect(socket: Socket) {
        synchronized(socketLock) { sockets.remove(socket) }
        runCatching { socket.close() }
    }

    private inner class Session(private val socket: Socket, private val streams: Streams) : RecognitionSession {
        private val eventsChannel = Channel<RecognitionEvent>(Channel.CONFLATED)
        override val events: Flow<RecognitionEvent> = eventsChannel.receiveAsFlow()
        private val writeMutex = Mutex()
        private val readerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val closed = CompletableDeferred<Unit>()
        private var finishSent = false
        init { readerScope.launch { receiveEvents() } }

        override suspend fun pushAudio(frame: AudioFrame) {
            check(!finishSent && !closed.isCompleted) { "Recognition session is closed" }
            writeMutex.withLock { io(socket) { streams.send(ExtensionServiceProtocol.PUSH_AUDIO, frame.pcm16le) } }
        }

        override suspend fun finish() {
            if (finishSent || closed.isCompleted) return
            finishSent = true
            writeMutex.withLock { io(socket) { streams.send(ExtensionServiceProtocol.FINISH_RECOGNITION, byteArrayOf()) } }
        }

        override suspend fun cancel() {
            try {
                if (!closed.isCompleted && writeMutex.tryLock()) {
                    try {
                        runCatching { io(socket) { streams.send(ExtensionServiceProtocol.CANCEL_RECOGNITION, byteArrayOf()) } }
                    } finally { writeMutex.unlock() }
                }
            } finally { close() }
        }

        private suspend fun receiveEvents() {
            try {
                while (!closed.isCompleted) {
                    val packet = io(socket) { streams.read() }
                    val type = packet.type()
                    val payload = packet.payload()
                    when (type) {
                        ExtensionServiceProtocol.EVENT_PARTIAL -> eventsChannel.send(readRecognition(payload, final = false))
                        ExtensionServiceProtocol.EVENT_FINAL -> {
                            eventsChannel.send(readRecognition(payload, final = true))
                            break
                        }
                        ExtensionServiceProtocol.EVENT_ERROR -> {
                            eventsChannel.send(remoteFailure(payload).toEvent())
                            break
                        }
                        else -> throw IOException("Unexpected extension response")
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                eventsChannel.trySend(RecognitionEvent.Error("network", error.message ?: "Extension connection failed"))
            } finally {
                eventsChannel.close()
                close()
            }
        }

        private fun readRecognition(payload: ByteArray, final: Boolean): RecognitionEvent {
            val input = DataInputStream(ByteArrayInputStream(payload))
            val text = LanExtensionWire.readString(input, MAX_TEXT_CHARS)
            val confidence = if (input.readBoolean()) input.readFloat().takeIf { it.isFinite() && it in 0f..1f } else null
            if (input.available() != 0) throw IOException("Trailing recognition payload")
            // A fixed language is already in DNS-SD. Keep the v1 TCP frame format unchanged.
            val language = host.manifest.languages.singleOrNull()
            return if (final) RecognitionEvent.Final(text, confidence, language)
                else RecognitionEvent.Partial(text, confidence, language)
        }

        private fun close() {
            if (closed.complete(Unit)) {
                disconnect(socket)
                eventsChannel.close()
                readerScope.coroutineContext[Job]?.cancel()
            }
        }
    }

    private class Streams(socket: Socket, private val apiVersion: Int) {
        private val input = DataInputStream(socket.getInputStream())
        private val output = DataOutputStream(socket.getOutputStream())

        fun handshake(extensionId: String) {
            LanExtensionWire.writeHandshake(output, extensionId, apiVersion)
        }

        @Synchronized fun send(type: Int, payload: ByteArray) {
            LanExtensionWire.write(output, type, payload)
        }

        fun read(): LanExtensionWire.Packet = LanExtensionWire.read(input)
    }

    private fun encode(block: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use(block)
        bytes.toByteArray()
    }

    private fun remoteFailure(payload: ByteArray): LanExtensionRemoteException {
        val input = DataInputStream(ByteArrayInputStream(payload))
        return LanExtensionRemoteException(LanExtensionWire.readString(input, 128), LanExtensionWire.readString(input, 2048))
    }

    private fun LanExtensionRemoteException.toEvent() = RecognitionEvent.Error(code, message.orEmpty())

    private class LanExtensionRemoteException(val code: String, override val message: String) : IOException(message)

    private companion object {
        const val MAX_TEXT_CHARS = 16_384
        const val CONNECT_TIMEOUT_MS = 5_000
        const val RESPONSE_TIMEOUT_MS = 30_000
    }
}
