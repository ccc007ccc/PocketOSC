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

// Serialize hardware capture across the local test and game-linked sessions, including teardown.
internal val voiceCaptureLock = Mutex()

/** A foreground-only clip, processed after microphone release. Results never leave this process. */
internal class VoiceTest(
    private val source: AudioSource,
    private val recognizer: Recognizer,
    private val translator: Translator?,
    private val options: TranslationOptions,
) {
    enum class Stage { STARTING, RECORDING, PROCESSING, COMPLETE, FAILED }

    var stage by mutableStateOf(Stage.STARTING)
        private set
    val busy get() = stage != Stage.COMPLETE && stage != Stage.FAILED
    var pages by mutableStateOf<List<TranslationPage>>(emptyList())
        private set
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
                val truncated = translator == null && held.get()
                if (truncated) {
                    // The microphone is already closed. Keep the gesture cancelable at the cap.
                    limitReached = true
                    released.await()
                }
                stage = Stage.PROCESSING
                val clip = pcm.copyOf(size).also { spoken = it }
                pcm.fill(0)
                val audio = AudioSegment(0, 0, 0, size * 1000L / AndroidAudioSource.RATE, clip, 0, AudioSegment.End.MUTED)
                if (translator == null) {
                    val transcript = withTimeoutOrNull(45_000) { recognizer.recognize(audio) }
                    ensureActive()
                    if (transcript == null || transcript.text.isBlank()) {
                        fail("未能识别清楚，或离线识别超时。试一段较短、清晰的话。")
                        return@launch
                    }
                    original = transcript.text
                    if (truncated || size == MAX_SAMPLES) notice = "已识别前 $MAX_SECONDS 秒。"
                    stage = Stage.COMPLETE
                    return@launch
                }
                val results = withTimeoutOrNull(45_000) {
                    TranslationBatch(recognizer, translator, timeoutMs = 20_000).preview(listOf(audio), options)
                }
                if (results.isNullOrEmpty()) {
                    fail("未能识别清楚，或离线识别超时。试一段较短、清晰的话。")
                    return@launch
                }
                val sentences = results.map(SentenceResult::sentence)
                val missing = results.flatMap(SentenceResult::missing).distinct()
                val planned = PagePlanner.plan(sentences, options.showOriginal, options.labels)
                original = sentences.joinToString("\n") { it.source.text }
                pages = planned
                notice = when {
                    planned.isEmpty() && missing.isNotEmpty() -> "已识别原文，未能生成译文。"
                    planned.isEmpty() -> "识别到的语言与目标语言相同。"
                    missing.isNotEmpty() -> "部分目标语言未能完成翻译。"
                    size == MAX_SAMPLES -> "已试译前 8 秒。"
                    else -> ""
                }
                stage = Stage.COMPLETE
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                fail(if (translator == null) "离线语音识别未完成，请检查模型状态后重试。"
                     else "离线试译未完成，请检查模型状态后重试。")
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
        pages = emptyList()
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
