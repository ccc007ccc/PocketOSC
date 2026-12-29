package io.pocketosc.extensions

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Plain TCP extension transport for a peer explicitly selected from the LAN discovery list. */
internal class LanExtensionClient(
    private val host: LanExtensionHost,
) : ExtensionRecognizer, ExtensionTranslator, AutoCloseable {
    private val socketLock = Any()
    private val sockets = mutableSetOf<Socket>()
    private var closed = false

    override suspend fun open(request: RecognitionRequest): RecognitionSession = withContext(Dispatchers.IO) {
        val socket = connect()
        try {
            val streams = Streams(socket, host.manifest.apiVersion)
            streams.handshake(host.manifest.id)
            streams.send(ExtensionServiceProtocol.OPEN_RECOGNITION, encode {
                writeNullableString(request.language, 64)
                require(request.hints.size <= 64) { "Too many recognition hints" }
                writeInt(request.hints.size)
                request.hints.forEach { writeString(it, 1024) }
            })
            Session(socket, streams)
        } catch (error: Exception) {
            disconnect(socket)
            throw error
        }
    }

    override suspend fun translate(request: TranslationRequest): TranslationResult = withContext(Dispatchers.IO) {
        require(request.text.length <= MAX_TEXT_CHARS) { "Translation text is too large" }
        val socket = connect()
        try {
            val streams = Streams(socket, host.manifest.apiVersion)
            streams.handshake(host.manifest.id)
            streams.send(ExtensionServiceProtocol.TRANSLATE, encode {
                writeString(request.text, MAX_TEXT_CHARS)
                writeNullableString(request.sourceLanguage, 64)
                writeString(request.targetLanguage, 64)
            })
            while (true) {
                val (type, payload) = streams.read()
                when (type) {
                    ExtensionServiceProtocol.EVENT_TRANSLATION_RESULT -> {
                        val input = DataInputStream(ByteArrayInputStream(payload))
                        val text = input.readString(MAX_TEXT_CHARS)
                        val source = input.readNullableString(64)
                        val target = input.readString(64)
                        return@withContext TranslationResult(text, source, target)
                    }
                    ExtensionServiceProtocol.EVENT_ERROR -> throw remoteFailure(payload)
                    else -> throw IOException("Unexpected extension response")
                }
            }
            @Suppress("UNREACHABLE_CODE")
            throw IOException("Extension closed without a response")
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

    private fun connect(): Socket {
        val socket = Socket()
        try {
            synchronized(socketLock) {
                check(!closed) { "Extension client is closed" }
                sockets.add(socket)
            }
            socket.tcpNoDelay = true
            socket.keepAlive = true
            host.network?.bindSocket(socket)
            socket.connect(host.endpoint, CONNECT_TIMEOUT_MS)
            socket.soTimeout = RESPONSE_TIMEOUT_MS
            return socket
        } catch (error: Exception) {
            disconnect(socket)
            throw error
        }
    }

    private fun disconnect(socket: Socket) {
        synchronized(socketLock) { sockets.remove(socket) }
        runCatching { socket.close() }
    }

    private inner class Session(private val socket: Socket, private val streams: Streams) : RecognitionSession {
        private val eventsChannel = Channel<RecognitionEvent>(Channel.BUFFERED)
        override val events: Flow<RecognitionEvent> = eventsChannel.receiveAsFlow()
        private val writeMutex = Mutex()
        private val readerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val closed = CompletableDeferred<Unit>()
        private var finishSent = false
        private val reader: Job = readerScope.launch { receiveEvents() }

        override suspend fun pushAudio(frame: AudioFrame) {
            check(!finishSent && !closed.isCompleted) { "Recognition session is closed" }
            withContext(Dispatchers.IO) {
                writeMutex.withLock { streams.send(ExtensionServiceProtocol.PUSH_AUDIO, frame.pcm16le) }
            }
        }

        override suspend fun finish() {
            if (finishSent || closed.isCompleted) return
            finishSent = true
            withContext(Dispatchers.IO) {
                writeMutex.withLock { streams.send(ExtensionServiceProtocol.FINISH_RECOGNITION, byteArrayOf()) }
            }
        }

        override suspend fun cancel() {
            if (!finishSent && !closed.isCompleted) {
                runCatching {
                    withContext(Dispatchers.IO) {
                        writeMutex.withLock { streams.send(ExtensionServiceProtocol.CANCEL_RECOGNITION, byteArrayOf()) }
                    }
                }
            }
            close()
        }

        private suspend fun receiveEvents() {
            try {
                while (!closed.isCompleted) {
                    val (type, payload) = withContext(Dispatchers.IO) { streams.read() }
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
            val text = input.readString(MAX_TEXT_CHARS)
            val confidence = if (input.readBoolean()) input.readFloat().takeIf(Float::isFinite) else null
            return if (final) RecognitionEvent.Final(text, confidence) else RecognitionEvent.Partial(text, confidence)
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

        fun read(): Pair<Int, ByteArray> = LanExtensionWire.read(input)
    }

    private fun encode(block: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use(block)
        bytes.toByteArray()
    }

    private fun remoteFailure(payload: ByteArray): LanExtensionRemoteException {
        val input = DataInputStream(ByteArrayInputStream(payload))
        return LanExtensionRemoteException(input.readString(128), input.readString(2048))
    }

    private fun LanExtensionRemoteException.toEvent() = RecognitionEvent.Error(code, message.orEmpty())

    private class LanExtensionRemoteException(val code: String, override val message: String) : IOException(message)

    private companion object {
        const val MAX_TEXT_CHARS = 16_384
        const val CONNECT_TIMEOUT_MS = 5_000
        const val RESPONSE_TIMEOUT_MS = 120_000
    }
}

internal object LanExtensionWire {
    const val MAGIC = 0x504f5845 // POXE
    const val PROTOCOL_VERSION = 1
    const val MAX_PACKET_BYTES = 128 * 1024

    fun writeHandshake(output: DataOutputStream, extensionId: String, apiVersion: Int) {
        output.writeInt(MAGIC)
        output.writeInt(PROTOCOL_VERSION)
        output.writeInt(apiVersion)
        output.writeString(extensionId, 96)
        output.flush()
    }

    fun write(output: DataOutputStream, type: Int, payload: ByteArray) {
        if (payload.size + 1 > MAX_PACKET_BYTES) throw IOException("Extension packet is too large")
        output.writeInt(payload.size + 1)
        output.writeByte(type)
        output.write(payload)
        output.flush()
    }

    fun read(input: DataInputStream): Pair<Int, ByteArray> {
        val length = input.readInt()
        if (length !in 1..MAX_PACKET_BYTES) throw IOException("Invalid extension packet size")
        val type = input.readUnsignedByte()
        val payload = ByteArray(length - 1)
        input.readFully(payload)
        return type to payload
    }
}

private fun DataOutputStream.writeString(value: String, maxChars: Int) {
    require(value.length <= maxChars) { "Extension string is too long" }
    val bytes = value.encodeToByteArray(throwOnInvalidSequence = true)
    require(bytes.size <= maxChars * 4) { "Extension string is too large" }
    writeInt(bytes.size)
    write(bytes)
}

private fun DataOutputStream.writeNullableString(value: String?, maxChars: Int) {
    writeBoolean(value != null)
    if (value != null) writeString(value, maxChars)
}

private fun DataInputStream.readString(maxChars: Int): String {
    val size = readInt()
    if (size !in 0..maxChars * 4) throw IOException("Invalid extension string size")
    val bytes = ByteArray(size)
    readFully(bytes)
    val value = bytes.decodeToString(throwOnInvalidSequence = true)
    if (value.length > maxChars) throw IOException("Extension string is too long")
    return value
}

private fun DataInputStream.readNullableString(maxChars: Int): String? = if (readBoolean()) readString(maxChars) else null
