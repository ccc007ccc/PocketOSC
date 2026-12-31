package io.pocketosc.translation

import io.pocketosc.extensions.ExtensionUnavailableException
import io.pocketosc.sharing.SharedModelFailure
import io.pocketosc.sharing.SHARED_FAILED
import io.pocketosc.online.OnlineError
import io.pocketosc.online.OnlineException
import io.pocketosc.online.OnlineRetry
import io.pocketosc.online.notice
import io.pocketosc.online.temporary
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

// Serialize hardware capture across manual dictation and caption sessions, including teardown.
internal val voiceCaptureLock = Mutex()

/** One foreground press. Audio is bounded by segment count, never by the duration of the press. */
internal class VoiceDictation(
    private val source: AudioSource,
    private val recognizer: Recognizer,
    private val live: Boolean = true,
    private val online: Boolean = false,
    onOnlineError: () -> Unit = {},
    private val feedback: (Cue) -> Unit = {},
) {
    private val speechRetry = OnlineRetry(onOnlineError)
    enum class Stage { STARTING, RECORDING, PROCESSING, COMPLETE, FAILED }
    enum class Cue { LISTENING, RELEASED, CANCELLED, WARNING, FAILED }

    var stage by mutableStateOf(Stage.STARTING)
        private set
    val busy get() = stage != Stage.COMPLETE && stage != Stage.FAILED
    var original by mutableStateOf("")
        private set
    var partial by mutableStateOf("")
        private set
    /** Only settled segments may be passed to a paid translation route. */
    var stable by mutableStateOf("")
        private set
    var interruption by mutableStateOf("")
        private set
    var notice by mutableStateOf("")
        private set
    var incomplete by mutableStateOf(false)
        private set
    private var captureLevel by mutableFloatStateOf(0f)
    val level get() = if (stage == Stage.RECORDING && isHeld) captureLevel else 0f

    private val held = AtomicBoolean(true)
    private val released = CompletableDeferred<Unit>()
    val isHeld get() = held.get()
    private var work: Job? = null
    private var preview: Job? = null
    private val text = DictationText()
    private val queue = Channel<SpeechInput>(4, onUndeliveredElement = SpeechInput::release)
    private val recognizing = AtomicBoolean(false)
    private val overrun = AtomicBoolean(false)

    fun start(scope: CoroutineScope) {
        check(work == null)
        work = scope.launch {
            try {
                // A failed recorder cancels the reader, including any inference in progress.
                coroutineScope {
                    val reader = launch { consume() }
                    val duration = record(this)
                    ensureActive()
                    if (isHeld) finish()
                    stopPreview(keepText = true)
                    stage = Stage.PROCESSING
                    queue.close()
                    reader.join()
                    ensureActive()
                    val result = text.value
                    when {
                        duration < MIN_MS -> fail("说话时间太短。请长按按钮说完一句，再松开。")
                        result.isBlank() && !sawSegment -> fail("没有听清声音。请靠近麦克风再试一次。")
                        result.isBlank() && recognizer is ExtensionRecognizerAdapter -> fail("未识别出语音，或识别超时。")
                        result.isBlank() && online -> fail(interruption.ifBlank { OnlineException(OnlineError.NO_SPEECH).notice() })
                        result.isBlank() -> fail("未能识别清楚，或离线识别超时。试一段较短、清晰的话。")
                        else -> {
                            original = result
                            stage = Stage.COMPLETE
                        }
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: ExtensionUnavailableException) {
                interrupted(EXTENSION_FAILED)
            } catch (_: SharedModelFailure) {
                interrupted(SHARED_FAILED)
            } catch (failure: OnlineException) {
                interrupted(failure.notice(recognition = true))
            } catch (_: Exception) {
                interrupted("麦克风不可用。请检查权限、系统麦克风开关或其他正在录音的应用。")
            } finally {
                queue.cancel()
                stopPreview()
                text.reset()
            }
        }
    }

    fun finish() {
        if (!held.getAndSet(false)) return
        if (stage == Stage.RECORDING) feedback(Cue.RELEASED)
        stopPreview(keepText = true)
        released.complete(Unit)
    }

    fun cancel() {
        val wasHeld = held.getAndSet(false)
        if (busy && (wasHeld || stage == Stage.PROCESSING)) feedback(Cue.CANCELLED)
        stopPreview()
        work?.cancel()
        original = ""
        interruption = ""
        notice = ""
    }

    private fun stopPreview(keepText: Boolean = false) {
        preview?.cancel()
        if (!keepText) {
            partial = ""
            stable = ""
        }
        captureLevel = 0f
    }

    private suspend fun interrupted(message: String) {
        if (text.value.isBlank()) return fail(message)
        // Capture is already closed. Do not lose earlier settled words, publish them as a
        // complete sentence, or write to the editor before the user can still slide to cancel.
        queue.cancel()
        stopPreview()
        incomplete = true
        interruption = message
        notice = message
        partial = text.value
        stage = Stage.PROCESSING
        feedback(Cue.FAILED)
        released.await()
        currentCoroutineContext().ensureActive()
        original = text.value
        stage = Stage.COMPLETE
    }

    private fun fail(message: String) {
        held.set(false)
        notice = message
        stage = Stage.FAILED
        feedback(Cue.FAILED)
    }

    private fun warnGap() {
        if (!incomplete) {
            incomplete = true
            notice = "部分语音未能识别，已暂停公开更新。松手后请检查草稿。"
            feedback(Cue.WARNING)
        }
    }

    private var sawSegment = false

    private suspend fun consume() = coroutineScope {
        for (audio in queue) {
            if (audio.reason == AudioSegment.End.PAUSE) {
                // Only the current, unfinished segment may have a speculative reading.
                preview = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        if (isHeld) recognize(audio)?.let { candidate ->
                            ensureActive()
                            if (isHeld) partial = text.append(candidate, audio.overlapMs > 0, provisional = true)
                        }
                    } finally { audio.release() }
                }
                continue
            }
            recognizing.set(true)
            try {
                preview?.cancelAndJoin()
                preview = null
                sawSegment = true
                if (overrun.getAndSet(false)) {
                    text.reset()
                    warnGap()
                }
                val candidate = recognize(audio)
                ensureActive()
                if (candidate == null) {
                    // A stable voiced span with no usable transcript is a gap, not a safe join.
                    warnGap()
                    text.gap()
                    if (isHeld) partial = text.value
                    continue
                }
                val rolled = text.rolled
                val joined = text.append(candidate, audio.overlapMs > 0, provisional = false)
                if (text.rolled && !rolled && !incomplete) {
                    notice = "已滚动，仅保留最近的语音文字。"
                    feedback(Cue.WARNING)
                }
                if (isHeld) {
                    stable = joined
                    partial = joined
                }
            } finally {
                recognizing.set(false)
                audio.release()
            }
        }
    }

    private suspend fun recognize(audio: SpeechInput): String? {
        val provisional = audio.reason == AudioSegment.End.PAUSE
        val onPartial: (TranslationLine) -> Unit = { line ->
            if (isHeld) {
                cleanTranscript(line.text).takeIf { it.isNotBlank() && it.hasSpeech() }
                    ?.let(PagePlanner::normalize)
                    ?.takeIf { it.hasSpeech() }
                    ?.let { partial = text.append(it, audio.overlapMs > 0, provisional = true) }
            }
        }
        return try {
            val result = if (online && audio !is SpeechStream) speechRetry.run {
                cleanTranscript(recognizer.recognize(audio, onPartial).text)
            } else withTimeoutOrNull(if (provisional) 4_000L else 15_000L) {
                cleanTranscript(recognizer.recognize(audio, onPartial).text)
            }
            if (result == null && !provisional) warnGap()
            result?.takeIf { it.hasSpeech() }?.let(PagePlanner::normalize)?.takeIf { it.hasSpeech() }
        } catch (failure: ExtensionUnavailableException) {
            throw failure
        } catch (failure: SharedModelFailure) {
            if (!failure.requestOnly) throw failure
            if (!provisional) warnGap()
            null
        } catch (failure: OnlineException) {
            // Keep the press alive, but never auto-post a transcript with a gap.
            if (failure.temporary) interruption = failure.notice()
            else if (failure.reason != OnlineError.NO_SPEECH) throw failure
            null
        } catch (_: Exception) {
            // Propagate gesture cancellation, but don't stop capture for a failed model request.
            currentCoroutineContext().ensureActive()
            if (!provisional) warnGap()
            null
        }
    }

    /** Never block AudioRecord on inference. Drop stale queued segments together on overload. */
    private fun offer(owner: CoroutineScope, audio: SpeechInput) {
        if (queue.trySend(audio).isSuccess) return
        if (audio.reason != AudioSegment.End.PAUSE) {
            if (!overrun.getAndSet(true)) owner.launch { warnGap() }
            while (true) (queue.tryReceive().getOrNull() ?: break).release()
            if (queue.trySend(audio).isSuccess) return
        }
        audio.release()
    }

    private suspend fun record(owner: CoroutineScope): Long = withContext(Dispatchers.IO) {
        voiceCaptureLock.withLock {
            if (!isHeld) return@withLock 0L
            val meter = SpeechMeter()
            val segmenter = Segmenter(0, 0, streaming = true, vad = meter::accept,
                earliestStreamMs = MIN_MS.toLong(), preferPauses = !online,
                onStream = if (recognizer is FrameRecognizer) { stream -> offer(owner, stream) } else null)
            var ms = 0L
            var previewed = false
            try {
                try {
                    source.open()
                    ensureActive()
                    while (isHeld) {
                        ensureActive()
                        val frame = source.read()
                        try {
                            if (!isHeld || frame == null && source.endOfInput()) break
                            check(frame != null && frame.size == Segmenter.FRAME_SAMPLES)
                            if (ms == 0L) owner.launch {
                                if (isHeld) {
                                    stage = Stage.RECORDING
                                    feedback(Cue.LISTENING)
                                }
                            }
                            val segment = segmenter.push(frame, ms)
                            ms += Segmenter.FRAME_MS
                            if (ms % 80 == 0L) captureLevel = meter.level
                            if (segment != null) {
                                offer(owner, segment)
                                previewed = false
                            } else if (live && !online && recognizer !is FrameRecognizer && !previewed && !recognizing.get()) {
                                segmenter.preview(PREVIEW_MS)?.let {
                                    offer(owner, it)
                                    previewed = true
                                }
                            }
                        } finally { frame?.fill(0) }
                    }
                } finally {
                    captureLevel = 0f
                    source.close()
                }
                ensureActive()
                if (ms >= MIN_MS) segmenter.finish()?.let { offer(owner, it) }
                ms
            } finally { segmenter.clear() }
        }
    }

    private companion object {
        const val MIN_MS = 200
        const val PREVIEW_MS = 1_200
    }
}
