package io.pocketosc.translation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

// Serialize hardware capture across the manual dictation and game-linked sessions, including teardown.
internal val voiceCaptureLock = Mutex()

/** One foreground press, with optional provisional recognition and a final full-clip pass. */
internal class VoiceDictation(
    private val source: AudioSource,
    private val recognizer: Recognizer,
    private val live: Boolean = false,
) {
    enum class Stage { STARTING, RECORDING, PROCESSING, COMPLETE, FAILED }

    var stage by mutableStateOf(Stage.STARTING)
        private set
    val busy get() = stage != Stage.COMPLETE && stage != Stage.FAILED
    var original by mutableStateOf("")
        private set
    var partial by mutableStateOf("")
        private set
    var notice by mutableStateOf("")
        private set
    var limitReached by mutableStateOf(false)
        private set
    private var captureLevel by mutableFloatStateOf(0f)
    val level get() = if (stage == Stage.RECORDING && isHeld && !limitReached) captureLevel else 0f

    private val held = AtomicBoolean(true)
    val isHeld get() = held.get()
    private val released = CompletableDeferred<Unit>()
    private val snapshots = if (live) Channel<ShortArray>(Channel.CONFLATED, onUndeliveredElement = { it.fill(0) }) else null
    private var preview: Job? = null
    private var work: Job? = null

    fun start(scope: CoroutineScope) {
        check(work == null)
        work = scope.launch {
            val pcm = ShortArray(MAX_SAMPLES)
            var spoken: ShortArray? = null
            try {
                val snapshots = snapshots
                if (snapshots != null) preview = launch {
                    for (clip in snapshots) try {
                        if (!held.get()) break
                        val candidate = try { recognize(clip, 12_000, AudioSegment.End.PAUSE) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { null }
                        ensureActive()
                        if (held.get() && !candidate.isNullOrBlank()) partial = candidate
                    } finally { clip.fill(0) }
                }
                val (size, heardSpeech) = try { record(pcm) }
                catch (cancellation: CancellationException) { throw cancellation }
                catch (_: Exception) {
                    fail("麦克风不可用。请检查权限、系统麦克风开关或其他正在录音的应用。")
                    return@launch
                }
                if (size < MIN_SAMPLES) {
                    fail("说话时间太短。请长按按钮说完一句，再松开。")
                    return@launch
                }
                if (!heardSpeech) {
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
                stopPreview()
                // Wait for native inference to release any PCM it still owns before the final pass.
                preview?.cancelAndJoin()
                val clip = pcm.copyOf(size).also { spoken = it }
                pcm.fill(0)
                val transcript = recognize(clip, 45_000, AudioSegment.End.MUTED)
                ensureActive()
                if (transcript.isNullOrBlank()) {
                    fail("未能识别清楚，或离线识别超时。试一段较短、清晰的话。")
                    return@launch
                }
                original = transcript
                if (truncated || size == MAX_SAMPLES) notice = "已识别前 $MAX_SECONDS 秒。"
                stage = Stage.COMPLETE
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                fail("离线语音识别未完成，请检查模型状态后重试。")
            } finally {
                stopPreview()
                pcm.fill(0)
                spoken?.fill(0)
            }
        }
    }

    fun finish() {
        held.set(false)
        stopPreview()
        released.complete(Unit)
    }

    fun cancel() {
        held.set(false)
        stopPreview()
        work?.cancel()
        original = ""
        notice = ""
    }

    private fun stopPreview() {
        snapshots?.cancel()
        preview?.cancel()
        partial = ""
        captureLevel = 0f
    }

    private suspend fun recognize(clip: ShortArray, timeoutMs: Long, end: AudioSegment.End): String? {
        val audio = AudioSegment(0, 0, 0, clip.size * 1000L / AndroidAudioSource.RATE, clip, 0, end)
        return try {
            withTimeoutOrNull(timeoutMs) {
                val text = cleanTranscript(recognizer.recognize(audio).text)
                if (text.isBlank()) null else PagePlanner.normalize(text).takeIf { it.hasSpeech() }
            }
        } catch (_: CancellationException) {
            // A cancelled engine request must not keep an otherwise active press busy.
            // A gesture or session cancellation still cancels the whole operation.
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private fun fail(message: String) {
        notice = message
        stage = Stage.FAILED
    }

    private data class Recording(val size: Int, val heardSpeech: Boolean)

    private suspend fun record(pcm: ShortArray): Recording = withContext(Dispatchers.IO) {
        voiceCaptureLock.withLock {
            if (!held.get()) return@withLock Recording(0, false)
            try {
                source.open()
                val deadline = System.nanoTime() + MAX_SECONDS * 1_000_000_000L
                var position = 0
                var nextPreview = PREVIEW_STEP
                val meter = SpeechMeter()
                var votes = 0
                var heardSpeech = false
                var newVoice = false
                if (held.get()) stage = Stage.RECORDING
                while (held.get() && position < pcm.size && System.nanoTime() < deadline) {
                    ensureActive()
                    val frame = source.read()
                    try {
                        if (!held.get() || System.nanoTime() >= deadline) break
                        check(frame != null && frame.size == Segmenter.FRAME_SAMPLES)
                        frame.copyInto(pcm, position)
                        position += frame.size
                        val voice = meter.accept(frame)
                        if (position % (4 * Segmenter.FRAME_SAMPLES) == 0) captureLevel = meter.level
                        // One spike from touching the button must not trigger automatic posting.
                        votes = ((votes shl 1) and 31) or if (voice != Vad.SILENCE) 1 else 0
                        if (votes.countOneBits() >= 3) {
                            heardSpeech = true
                            newVoice = true
                        }
                        val snapshots = snapshots
                        if (snapshots != null && position >= nextPreview && newVoice) {
                            val clip = pcm.copyOf(position)
                            if (snapshots.trySend(clip).isFailure) clip.fill(0)
                            nextPreview = position + PREVIEW_STEP
                            votes = 0
                            newVoice = false
                        }
                    } finally { frame?.fill(0) }
                }
                Recording(position, heardSpeech)
            } finally {
                captureLevel = 0f
                source.close()
            }
        }
    }

    companion object {
        const val MAX_SECONDS = 8
        private const val MAX_SAMPLES = AndroidAudioSource.RATE * MAX_SECONDS
        private const val MIN_SAMPLES = AndroidAudioSource.RATE / 5
        private const val PREVIEW_STEP = AndroidAudioSource.RATE * 12 / 10
    }
}
