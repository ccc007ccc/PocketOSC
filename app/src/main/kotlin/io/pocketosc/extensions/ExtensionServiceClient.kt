package io.pocketosc.extensions

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import io.pocketosc.extensions.ExtensionServiceProtocol.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Each request owns exactly one binding. Android shares the service process across
 * simultaneous calls, while a late callback can only complete its original request. */
internal class ExtensionServiceClient(
    private val context: Context,
    private val extensionId: String,
    private val revision: String,
    private val timeoutMs: Long = 30_000L,
) : ExtensionEngine {
    private val component = ComponentName(context, ExtensionWorker::class.java)
    private val active = ConcurrentHashMap<Long, Request>()
    @Volatile private var closed = false

    override fun close() {
        closed = true
        active.values.toList().forEach { it.disconnect() }
    }

    /** Only the private, on-device speech worker can acknowledge this message. */
    suspend fun prepareSpeech() = Preparation().execute(PREPARE_LOCAL_SPEECH, Bundle())

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        require(request.text.length in 1..MAX_TEXT && request.targetLanguage.length in 1..64)
        return Translation(request.targetLanguage).execute(TRANSLATE, Bundle().apply {
            putString("text", request.text)
            putString("sourceLanguage", request.sourceLanguage)
            putString("targetLanguage", request.targetLanguage)
        })
    }

    override suspend fun open(request: RecognitionRequest): RecognitionSession {
        require(request.hints.size <= 64 && request.hints.all { it.length <= 1024 })
        val call = Speech()
        return try {
            call.start()
            call.send(OPEN_RECOGNITION, Bundle().apply {
                putString("language", request.language)
                putStringArrayList("hints", ArrayList(request.hints))
            })
            call
        } catch (error: Throwable) {
            call.abort()
            throw error
        }
    }

    private abstract inner class Request : ServiceConnection {
        private val id = ids.incrementAndGet()
        private val ready = CompletableDeferred<Messenger>()
        @Volatile private var remote: Messenger? = null
        private var bound = false
        private var done = false
        private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (active[id] !== this || message.sendingUid != android.os.Process.myUid()) return@Handler true
            try {
                val data = message.data
                if (data.getLong(EXTRA_REQUEST_ID, -1) != id ||
                    data.getString(EXTRA_EXTENSION_ID) != extensionId ||
                    data.getInt(EXTRA_API_VERSION, -1) != API_VERSION) {
                    disconnect()
                } else receive(message.what, data)
            } catch (_: RuntimeException) {
                disconnect()
            }
            true
        })

        suspend fun start() {
            synchronized(this) {
                active[id] = this
                if (closed || done) throw ExtensionUnavailableException()
                val intent = Intent(ACTION_BIND).setComponent(component)
                // Android can allocate a connection record even when bindService returns false.
                bound = true
                val accepted = try {
                    context.bindService(intent, this, Context.BIND_AUTO_CREATE)
                } catch (_: SecurityException) {
                    false
                }
                if (!accepted) throw ExtensionUnavailableException()
            }
            withTimeoutOrNull(minOf(timeoutMs, 6_000L)) { ready.await() } ?: throw ExtensionUnavailableException()
        }

        protected abstract fun receive(type: Int, data: Bundle)
        protected abstract fun end()

        suspend fun send(type: Int, payload: Bundle = Bundle()) = withContext(Dispatchers.IO) {
            val messenger = remote ?: throw ExtensionUnavailableException()
            val message = Message.obtain(null, type).also {
                it.replyTo = replies
                it.data = payload.apply {
                    putString(EXTRA_EXTENSION_ID, extensionId)
                    putInt(EXTRA_API_VERSION, API_VERSION)
                    putLong(EXTRA_REQUEST_ID, id)
                    putString(EXTENSION_REVISION, revision)
                }
            }
            try {
                messenger.send(message)
            } catch (_: RemoteException) {
                disconnect()
                throw ExtensionUnavailableException()
            }
        }

        suspend fun abort() {
            try {
                if (remote != null) withContext(NonCancellable) {
                    runCatching { send(CANCEL_REQUEST) }
                }
            } finally {
                disconnect()
            }
        }

        @Synchronized final override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (!done && bound && name == component) {
                val messenger = Messenger(binder)
                remote = messenger
                ready.complete(messenger)
            }
        }

        final override fun onServiceDisconnected(name: ComponentName) = disconnect()
        final override fun onBindingDied(name: ComponentName) = disconnect()
        final override fun onNullBinding(name: ComponentName) = disconnect()

        fun disconnect() {
            val unbind = synchronized(this) {
                if (done) return
                done = true
                remote = null
                active.remove(id, this)
                bound.also { bound = false }
            }
            if (unbind) runCatching { context.unbindService(this) }
            ready.completeExceptionally(ExtensionUnavailableException())
            end()
        }
    }

    private abstract inner class Response<T : Any> : Request() {
        protected val result = CompletableDeferred<T>()

        suspend fun execute(type: Int, data: Bundle): T = try {
            withTimeoutOrNull(timeoutMs) {
                start()
                send(type, data)
                result.await()
            } ?: throw ExtensionUnavailableException()
        } finally {
            if (result.isCompleted) disconnect() else abort()
        }

        final override fun end() { result.completeExceptionally(ExtensionUnavailableException()) }
    }

    private inner class Preparation : Response<Unit>() {
        override fun receive(type: Int, data: Bundle) {
            if (type == LOCAL_SPEECH_READY) result.complete(Unit)
            disconnect()
        }
    }

    private inner class Translation(private val target: String) : Response<TranslationResult>() {
        override fun receive(type: Int, data: Bundle) {
            val text = data.getString("text").orEmpty()
            if (type == EVENT_TRANSLATION_RESULT && target.equals(data.getString("targetLanguage"), true) &&
                text.isNotBlank() && text.length <= MAX_TEXT) {
                result.complete(TranslationResult(text, data.getString("sourceLanguage"), target))
            }
            disconnect()
        }
    }

    private inner class Speech : Request(), RecognitionSession {
        private val channel = Channel<RecognitionEvent>(Channel.CONFLATED)
        override val events = channel.receiveAsFlow()
        @Volatile private var finished = false

        override suspend fun pushAudio(frame: AudioFrame) {
            check(!finished)
            send(PUSH_AUDIO, Bundle().apply {
                putByteArray("pcm16le", frame.pcm16le)
                putInt("sampleRateHz", frame.sampleRateHz)
                putInt("channels", frame.channels)
            })
        }

        override suspend fun finish() {
            if (finished) return
            finished = true
            send(FINISH_RECOGNITION)
        }

        override suspend fun cancel() = abort()

        override fun receive(type: Int, data: Bundle) {
            val text = data.getString("text").orEmpty()
            val language = data.getString("language")?.takeIf { it.length <= 64 }
            val confidence = data.getFloat("confidence", Float.NaN).takeIf { it.isFinite() && it in 0f..1f }
            when {
                text.length > MAX_TEXT -> disconnect()
                type == EVENT_PARTIAL -> channel.trySend(RecognitionEvent.Partial(text, confidence, language))
                type == EVENT_FINAL -> {
                    channel.trySend(RecognitionEvent.Final(text, confidence, language))
                    channel.close()
                    disconnect()
                }
                else -> disconnect()
            }
        }

        override fun end() {
            channel.trySend(RecognitionEvent.Error("unavailable", "Extension unavailable"))
            channel.close()
        }
    }

    private companion object {
        val ids = AtomicLong()
        const val MAX_TEXT = 16_384
    }
}
