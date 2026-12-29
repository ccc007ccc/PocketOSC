package io.pocketosc.extensions

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Messenger transport for an extension service running in another APK/process. */
internal class ExtensionServiceClient(
    private val context: Context,
    private val descriptor: ExtensionServiceDescriptor,
) : ExtensionRecognizer, ExtensionTranslator, AutoCloseable {
    private val connection = Connection()

    override fun close() = connection.close()

    fun matches(other: ExtensionServiceDescriptor) = descriptor == other

    override suspend fun open(request: RecognitionRequest): RecognitionSession {
        val requestId = connection.nextRequestId()
        val session = Session(requestId)
        try {
            connection.send(requestId, ExtensionServiceProtocol.OPEN_RECOGNITION, Bundle().apply {
                putString("language", request.language)
                putStringArrayList("hints", ArrayList(request.hints))
            })
            return session
        } catch (error: Exception) {
            session.close()
            throw error
        }
    }

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        val requestId = connection.nextRequestId()
        val result = CompletableDeferred<TranslationResult>()
        connection.translationWaiters[requestId] = result
        try {
            connection.send(requestId, ExtensionServiceProtocol.TRANSLATE, Bundle().apply {
                putString("text", request.text)
                putString("sourceLanguage", request.sourceLanguage)
                putString("targetLanguage", request.targetLanguage)
            })
            return result.await()
        } finally {
            connection.translationWaiters.remove(requestId)
            connection.releaseIfIdle()
        }
    }

    private inner class Session(private val requestId: Long) : RecognitionSession {
        // Messenger replies arrive on the main looper through a non-suspending Handler.
        // Keep the newest partial and let terminal final/error events replace it so a
        // burst of previews cannot fill the queue and discard the only final result.
        private val eventsChannel = Channel<RecognitionEvent>(Channel.CONFLATED)
        override val events: Flow<RecognitionEvent> = eventsChannel.receiveAsFlow()
        private var closed = false
        private var finishSent = false

        init { connection.sessions[requestId] = eventsChannel }

        override suspend fun pushAudio(frame: AudioFrame) {
            check(!closed) { "Recognition session is closed" }
            connection.send(requestId, ExtensionServiceProtocol.PUSH_AUDIO, Bundle().apply {
                putByteArray("pcm16le", frame.pcm16le)
                putInt("sampleRateHz", frame.sampleRateHz)
                putInt("channels", frame.channels)
            })
        }

        override suspend fun finish() {
            if (closed || finishSent) return
            try {
                connection.send(requestId, ExtensionServiceProtocol.FINISH_RECOGNITION, Bundle())
                finishSent = true
            } catch (error: Exception) {
                close()
                throw error
            }
        }

        override suspend fun cancel() {
            if (!closed && !finishSent) connection.cancel(requestId)
            close()
        }

        internal fun close() {
            if (closed) return
            closed = true
            connection.sessions.remove(requestId)?.close()
            connection.releaseIfIdle()
        }
    }

    private inner class Connection : ServiceConnection {
        private val lock = Mutex()
        private var ready = CompletableDeferred<Messenger>()
        private var nextId = 1L
        private var bound = false
        private var remote: Messenger? = null
        val sessions = ConcurrentHashMap<Long, Channel<RecognitionEvent>>()
        val translationWaiters = ConcurrentHashMap<Long, CompletableDeferred<TranslationResult>>()
        private val incoming = Messenger(Handler(Looper.getMainLooper()) { message -> handle(message) })

        suspend fun nextRequestId(): Long = lock.withLock { nextId++ }

        suspend fun send(requestId: Long, type: Int, payload: Bundle) {
            val messenger = connect()
            val message = requestMessage(requestId, type, payload)
            try { messenger.send(message) }
            catch (error: RemoteException) { throw IllegalStateException("Extension service disconnected", error) }
        }

        /** Cancellation is best effort. It must never wait for a dead service to reconnect. */
        fun cancel(requestId: Long) {
            val messenger = synchronized(this) { remote } ?: return
            try { messenger.send(requestMessage(requestId, ExtensionServiceProtocol.CANCEL_RECOGNITION, Bundle())) }
            catch (_: RemoteException) { }
        }

        private fun requestMessage(requestId: Long, type: Int, payload: Bundle) = Message.obtain(null, type).apply {
            replyTo = incoming
            data = Bundle(payload).apply {
                putString(ExtensionServiceProtocol.EXTRA_EXTENSION_ID, descriptor.extensionId)
                putInt(ExtensionServiceProtocol.EXTRA_API_VERSION, descriptor.apiVersion)
                putLong(ExtensionServiceProtocol.EXTRA_REQUEST_ID, requestId)
            }
        }

        private suspend fun connect(): Messenger {
            lateinit var pending: CompletableDeferred<Messenger>
            synchronized(this) {
                remote?.let { return it }
                pending = ready
                if (!bound) {
                    bound = true
                    val intent = Intent(ExtensionServiceProtocol.ACTION_BIND).apply {
                        component = ComponentName(descriptor.packageName, descriptor.serviceClass)
                    }
                    if (!context.bindService(intent, this, Context.BIND_AUTO_CREATE)) {
                        bound = false
                        pending.completeExceptionally(IllegalStateException("Cannot bind extension service"))
                        ready = CompletableDeferred()
                    }
                }
            }
            return pending.await()
        }

        private fun handle(message: Message): Boolean {
            val data = message.data
            val requestId = data.getLong(ExtensionServiceProtocol.EXTRA_REQUEST_ID, -1)
            when (message.what) {
                ExtensionServiceProtocol.EVENT_PARTIAL -> sessions[requestId]?.trySend(
                    RecognitionEvent.Partial(data.getString("text").orEmpty(), data.getFloat("confidence", Float.NaN).takeUnless(Float::isNaN)))
                ExtensionServiceProtocol.EVENT_FINAL -> sessions[requestId]?.trySend(
                    RecognitionEvent.Final(data.getString("text").orEmpty(), data.getFloat("confidence", Float.NaN).takeUnless(Float::isNaN)))
                ExtensionServiceProtocol.EVENT_ERROR -> {
                    sessions[requestId]?.trySend(RecognitionEvent.Error(data.getString("code").orEmpty(), data.getString("message").orEmpty()))
                    translationWaiters[requestId]?.completeExceptionally(IllegalStateException(data.getString("message").orEmpty()))
                }
                ExtensionServiceProtocol.EVENT_TRANSLATION_RESULT -> translationWaiters[requestId]?.complete(
                    TranslationResult(data.getString("text").orEmpty(), data.getString("sourceLanguage"), data.getString("targetLanguage").orEmpty()))
                else -> return false
            }
            if (message.what == ExtensionServiceProtocol.EVENT_FINAL || message.what == ExtensionServiceProtocol.EVENT_ERROR) {
                sessions.remove(requestId)?.close()
                releaseIfIdle()
            }
            return true
        }

        override fun onServiceConnected(name: ComponentName, binder: android.os.IBinder) {
            synchronized(this) {
                remote = Messenger(binder)
                ready.complete(remote!!)
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            remote = null
            synchronized(this) {
                if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException("Extension service disconnected"))
                ready = CompletableDeferred()
            }
            failRequests("Extension service disconnected")
        }

        override fun onBindingDied(name: ComponentName) {
            remote = null
            val error = IllegalStateException("Extension service binding died")
            synchronized(this) {
                if (!ready.isCompleted) ready.completeExceptionally(error)
                ready = CompletableDeferred()
                if (bound) {
                    bound = false
                    runCatching { context.unbindService(this) }
                }
            }
            failRequests(error.message.orEmpty())
        }

        override fun onNullBinding(name: ComponentName) {
            remote = null
            val error = IllegalStateException("Extension service returned an empty binder")
            synchronized(this) {
                if (!ready.isCompleted) ready.completeExceptionally(error)
                ready = CompletableDeferred()
                if (bound) {
                    bound = false
                    runCatching { context.unbindService(this) }
                }
            }
            failRequests(error.message.orEmpty())
        }

        private fun failRequests(message: String) {
            sessions.values.forEach { it.trySend(RecognitionEvent.Error("disconnected", message)) }
            translationWaiters.values.forEach { it.completeExceptionally(IllegalStateException(message)) }
        }

        fun close() {
            sessions.values.forEach { it.close() }
            sessions.clear()
            translationWaiters.values.forEach { it.cancel(CancellationException("Extension removed")) }
            translationWaiters.clear()
            synchronized(this) {
                if (bound) {
                    bound = false
                    runCatching { context.unbindService(this) }
                }
                remote = null
                ready = CompletableDeferred()
            }
        }

        fun releaseIfIdle() {
            if (sessions.isNotEmpty() || translationWaiters.isNotEmpty()) return
            synchronized(this) {
                if (sessions.isNotEmpty() || translationWaiters.isNotEmpty()) return
                if (bound) {
                    bound = false
                    remote = null
                    runCatching { context.unbindService(this) }
                }
                if (ready.isCompleted) ready = CompletableDeferred()
            }
        }
    }
}
