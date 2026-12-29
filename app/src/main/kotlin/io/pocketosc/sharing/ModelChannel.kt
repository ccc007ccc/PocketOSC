package io.pocketosc.sharing

import io.pocketosc.translation.AudioSegment
import io.pocketosc.translation.Recognizer
import io.pocketosc.translation.TranslationLine
import io.pocketosc.translation.Translator
import io.pocketosc.translation.mtLanguages
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Close a blocked accept, TLS handshake, read or write as soon as its owner is cancelled. */
internal suspend fun <T> java.io.Closeable.whileOpen(block: suspend CoroutineScope.() -> T): T =
    withContext(Dispatchers.IO) {
        val guard = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { runCatching { close() } }
        }
        try { block() } finally { guard.cancel() }
    }

/** One approved TLS connection carries independent recognition and translation requests.
 * Only the writer owns queued buffers. A stalled peer never blocks the capture thread. */
internal class ModelChannel(private val socket: Socket) {
    private val outgoing = Channel<ModelFrame>(8, onUndeliveredElement = { it.clear() })

    fun send(frame: ModelFrame) {
        if (!outgoing.trySend(frame).isSuccess) {
            frame.clear()
            throw SharedModelFailure()
        }
    }

    suspend fun read(client: Boolean, handle: (ModelFrame) -> Unit) = socket.whileOpen {
        socket.soTimeout = 45_000
        val input = DataInputStream(socket.getInputStream().buffered())
        val output = DataOutputStream(socket.getOutputStream().buffered())
        val writer = launch {
            for (frame in outgoing) {
                try { frame.write(output) } finally { frame.clear() }
            }
        }
        val heartbeat = if (client) launch {
            while (isActive) {
                delay(15_000)
                send(ModelFrame(ModelFrame.PING, 0))
            }
        } else null
        try {
            while (isActive) {
                val frame = ModelFrame.read(input)
                try { handle(frame) } catch (error: Exception) { frame.clear(); throw error }
            }
        } finally {
            heartbeat?.cancel()
            outgoing.cancel()
            writer.cancel()
        }
    }

    suspend fun serve(engines: SharedEngines) = coroutineScope {
        val work = ConcurrentHashMap<Int, Job>()
        read(client = false) { frame ->
            val id = frame.id
            when (frame.kind) {
                ModelFrame.PING -> send(ModelFrame(ModelFrame.PONG, 0))
                ModelFrame.CANCEL -> work[id]?.cancel()
                ModelFrame.SPEECH, ModelFrame.TRANSLATE -> {
                    require(id !in work.keys)
                    if (work.size >= 2) {
                        frame.clear()
                        send(ModelFrame(ModelFrame.FAILED, id))
                        return@read
                    }
                    val task = launch(start = CoroutineStart.LAZY) {
                        val result = try {
                            withTimeoutOrNull(30_000) { engines.infer(frame) }
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { null }
                        if (isActive) send(result ?: ModelFrame(ModelFrame.FAILED, id))
                        else result?.clear()
                    }
                    work[id] = task
                    task.invokeOnCompletion { frame.clear(); work.remove(id, task) }
                    task.start()
                }
                else -> throw SharedModelFailure()
            }
        }
    }
}

/** This object can never switch to another peer. A lost session fails closed. */
internal class ModelPeer(val offer: ModelOffer, val address: String)

internal class ModelClient(val peer: ModelPeer, private val wire: ModelChannel) :
    Recognizer, Translator {
    private val slots = Semaphore(2)
    private val serial = AtomicInteger()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<TranslationLine>>()
    @Volatile private var closed = false

    suspend fun listen() {
        try {
            wire.read(client = true) { frame ->
                try {
                    when (frame.kind) {
                        ModelFrame.PONG -> Unit
                        ModelFrame.RESULT -> pending[frame.id]?.complete(frame.line())
                        ModelFrame.FAILED -> pending[frame.id]?.completeExceptionally(SharedModelFailure(requestOnly = true))
                        else -> throw SharedModelFailure()
                    }
                } finally { frame.clear() }
            }
        } finally {
            closed = true
            pending.values.forEach { it.completeExceptionally(SharedModelFailure()) }
        }
    }

    private suspend fun request(frame: (Int) -> ModelFrame): TranslationLine = slots.withPermit {
        val id = serial.incrementAndGet()
        val result = CompletableDeferred<TranslationLine>()
        pending[id] = result
        try {
            if (closed) throw SharedModelFailure()
            currentCoroutineContext().ensureActive()
            wire.send(frame(id))
            withTimeoutOrNull(32_000) { result.await() } ?: throw SharedModelFailure(requestOnly = true)
        } finally {
            pending.remove(id)
            if (!result.isCompleted && !closed) runCatching { wire.send(ModelFrame(ModelFrame.CANCEL, id)) }
        }
    }

    override suspend fun recognize(segment: AudioSegment): TranslationLine {
        if (!peer.offer.available(true)) throw SharedModelFailure()
        return request { ModelFrame.speech(it, segment.pcm) }
    }

    override suspend fun translate(source: TranslationLine, target: String): String {
        if (!peer.offer.available(false) || target !in mtLanguages) throw SharedModelFailure()
        val reply = request { ModelFrame.line(ModelFrame.TRANSLATE, it, target, source.text) }
        if (reply.language != target || reply.text.isBlank()) throw SharedModelFailure()
        return reply.text
    }
}
