package io.pocketfbt.translation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

// Serialize hardware capture across the manual dictation and game-linked sessions, including teardown.
internal val voiceCaptureLock = Mutex()

/** A foreground-only clip, processed after microphone release. Results never leave this process. */
internal class VoiceDictation(
    private val source: AudioSource,
    private val recognizer: Recognizer,
) {
    enum class Stage { STARTING, RECORDING, PROCESSING, COMPLETE, FAILED }

    var stage by mutableStateOf(Stage.STARTING)
        private set
    val busy get() = stage != Stage.COMPLETE && stage != Stage.FAILED
    var original by mutableStateOf("")
        private set
    var notice by mutableStateOf("")
        private set
    var limitReached by mutableStateOf(false)
        private set

    private val held = AtomicBoolean(true)
    private val released = CompletableDeferred<Unit>()
    private var work: Job? = null

    fun start(scope: CoroutineScope) {
        check(work == null)
        work = scope.launch {
            val pcm = ShortArray(MAX_SAMPLES)
            var spoken: ShortArray? = null
            try {
                val size = try { record(pcm) }
                catch (cancellation: CancellationException) { throw cancellation }
                catch (_: Exception) {
                    fail("麦克风不可用。请检查权限、系统麦克风开关或其他正在录音的应用。")
                    return@launch
                }
                if (size < MIN_SAMPLES) {
                    fail("说话时间太短。请长按按钮说完一句，再松开。")
                    return@launch
                }
                if ((0 until size).none { pcm[it].toInt() !in -150..150 }) {
                    fail("没有听清声音。请靠近麦克风再试一次。")
                    return@launch
                }
                val truncated = held.get()
                if (truncated) {
                    // The microphone is already closed. Keep the gesture cancelable at the cap.
                    limitReached = true
                    released.await()
                }
                stage = Stage.PROCESSING
                val clip = pcm.copyOf(size).also { spoken = it }
                pcm.fill(0)
                val audio = AudioSegment(0, 0, 0, size * 1000L / AndroidAudioSource.RATE, clip, 0, AudioSegment.End.MUTED)
                val transcript = withTimeoutOrNull(45_000) { recognizer.recognize(audio) }
                ensureActive()
                if (transcript == null || transcript.text.isBlank()) {
                    fail("未能识别清楚，或离线识别超时。试一段较短、清晰的话。")
                    return@launch
                }
                original = transcript.text
                if (truncated || size == MAX_SAMPLES) notice = "已识别前 $MAX_SECONDS 秒。"
                stage = Stage.COMPLETE
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                fail("离线语音识别未完成，请检查模型状态后重试。")
            } finally {
                pcm.fill(0)
                spoken?.fill(0)
            }
        }
    }

    fun finish() {
        held.set(false)
        released.complete(Unit)
    }

    fun cancel() {
        held.set(false)
        work?.cancel()
        original = ""
        notice = ""
    }

    private fun fail(message: String) {
        notice = message
        stage = Stage.FAILED
    }

    private suspend fun record(pcm: ShortArray): Int = withContext(Dispatchers.IO) {
        voiceCaptureLock.withLock {
            if (!held.get()) return@withLock 0
            try {
                source.open()
                val deadline = System.nanoTime() + MAX_SECONDS * 1_000_000_000L
                var position = 0
                if (held.get()) stage = Stage.RECORDING
                while (held.get() && position < pcm.size && System.nanoTime() < deadline) {
                    ensureActive()
                    val frame = source.read()
                    try {
                        if (!held.get() || System.nanoTime() >= deadline) break
                        check(frame != null && frame.size == Segmenter.FRAME_SAMPLES)
                        frame.copyInto(pcm, position)
                        position += frame.size
                    } finally { frame?.fill(0) }
                }
                position
            } finally { source.close() }
        }
    }

    companion object {
        const val MAX_SECONDS = 8
        private const val MAX_SAMPLES = AndroidAudioSource.RATE * MAX_SECONDS
        private const val MIN_SAMPLES = AndroidAudioSource.RATE / 5
    }
}
