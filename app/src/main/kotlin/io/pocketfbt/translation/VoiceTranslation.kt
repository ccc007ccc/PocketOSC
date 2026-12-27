package io.pocketfbt.translation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Owns just one explicitly started recording. All displayed text stays on the phone. */
internal class VoiceTranslation(
    private val scope: CoroutineScope,
    private val source: AudioSource,
    private val recognizer: Recognizer,
    private val translator: Translator,
    private val options: TranslationOptions,
    private val onFailure: (String) -> Unit,
) {
    var state by mutableStateOf(MicGate.State.STOPPED)
        private set
    var status by mutableStateOf("")
        private set
    var pages by mutableStateOf<List<TranslationPage>>(emptyList())
        private set
    private var work: Deferred<*>? = null
    private val accepting = AtomicBoolean(false)
    private val queuedSamples = AtomicInteger(0)
    private sealed interface Event {
        val generation: Long
        data class Segment(val audio: AudioSegment) : Event { override val generation get() = audio.generation }
        data class TurnClosed(override val generation: Long, val turn: Long) : Event
    }
    private val queue = Channel<Event>(12, onUndeliveredElement = ::discard)
    private var capture: Job? = null
    private var process: Job? = null
    private var watchdog: Job? = null
    private val gate = MicGate(source, ::nowMs, ::classify, { segment ->
        queuedSamples.addAndGet(segment.pcm.size)
        enqueue(Event.Segment(segment))
    }, onCancel = { cancelled ->
        // All producers are serialized by MicGate. Nothing from a newer generation is queued yet.
        while (true) discard(queue.tryReceive().getOrNull() ?: break)
        scope.launch {
            if (!accepting.get()) return@launch
            if (activeGeneration == cancelled) work?.cancel()
            if (publishedGeneration == cancelled) pages = emptyList()
            showResync()
        }
    }, onTurnClosed = { generation, turn -> enqueue(Event.TurnClosed(generation, turn)) }, ownsSource = false)
    private var activeGeneration = 0L
    private var publishedGeneration = 0L

    /** On main after foreground service promotion; the blocking capture operations run on IO. */
    fun start() {
        check(accepting.compareAndSet(false, true))
        status = STARTING
        process = scope.launch { process() }
        capture = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    captureLock.withLock {
                        ensureActive()
                        if (!accepting.get()) return@withLock
                        try {
                            source.open()
                            ensureActive()
                            if (!accepting.get()) return@withLock
                            gate.start()
                            while (accepting.get() && gate.state != MicGate.State.STOPPED) {
                                ensureActive()
                                gate.read()
                            }
                        } finally {
                            gate.stop()
                            source.close()
                        }
                    }
                }
                if (accepting.get()) onFailure("录音已中断或输入设备已变化，请重新启动。")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (accepting.get()) onFailure("手机麦克风不可用，请检查权限和系统麦克风开关。") }
        }
        watchdog = scope.launch {
            while (accepting.get()) {
                gate.tick()
                val current = gate.state
                if ((status == STARTING && current != MicGate.State.STOPPED) ||
                    (status == RESYNC && (current == MicGate.State.MUTED || current == MicGate.State.OPEN))) status = ""
                state = current
                delay(75)
            }
        }
    }

    /** Receiver thread. Never dispatch game state through a delayed UI update. */
    fun signal(signals: List<MicSignal>, receivedMs: Long) {
        if (!accepting.get()) return
        gate.signals(signals, receivedMs)
    }

    fun stop() {
        accepting.set(false)
        watchdog?.cancel()
        capture?.cancel()
        process?.cancel()
        work?.cancel()
        queue.cancel()
        gate.stop()
        state = MicGate.State.STOPPED
        pages = emptyList()
        status = ""
    }

    private fun showResync() {
        if (gate.state == MicGate.State.WAITING_FOR_MUTE) status = RESYNC
    }

    private fun discard(event: Event) {
        if (event is Event.Segment) {
            event.audio.pcm.fill(0)
            queuedSamples.addAndGet(-event.audio.pcm.size)
        }
    }

    private fun enqueue(event: Event) {
        if (!accepting.get()) {
            discard(event)
        } else if (queuedSamples.get() > 16 * 16_000 || queue.trySend(event).isFailure) {
            discard(event)
            if (accepting.getAndSet(false)) {
                gate.invalidate()
                scope.launch { onFailure("手机来不及处理音频，已停止录音并丢弃积压。") }
            }
        }
    }

    private suspend fun process() {
        var assembler = SentenceAssembler()
        var generation = 0L
        var turn = 0L
        var language = "und"
        var awaitingFragment = false
        while (true) {
            val event = if (awaitingFragment) withTimeoutOrNull(350) { queue.receive() } else queue.receive()
            if (event == null) {
                if (accepting.get() && gate.generation == generation) translate(generation, language, assembler.flush())
                awaitingFragment = false
                continue
            }
            try {
                if (!accepting.get() || gate.generation != event.generation) continue
                val turnId = when (event) {
                    is Event.Segment -> event.audio.turnId
                    is Event.TurnClosed -> event.turn
                }
                if (generation != event.generation || turn != turnId) {
                    assembler = SentenceAssembler()
                    generation = event.generation
                    turn = turnId
                    awaitingFragment = false
                }
                when (event) {
                    is Event.TurnClosed -> {
                        translate(generation, language, assembler.flush())
                        awaitingFragment = false
                    }
                    is Event.Segment -> {
                        status = "正在离线识别…"
                        val line = work(generation) {
                            withTimeoutOrNull(RECOGNIZE_MS) { recognizer.recognize(event.audio) }
                        }
                        if (line == null) {
                            if (accepting.get() && gate.generation == generation) status = "未识别出语音，或识别超时。"
                            continue
                        }
                        if (line.language != language) translate(generation, language, assembler.flush())
                        language = line.language
                        val current = assembler.accept(line.text, nowMs(), event.audio.overlapMs > 0)
                        translate(generation, language, current)
                        awaitingFragment = assembler.awaitingFragment
                    }
                }
            } finally { discard(event) }
        }
    }

    private suspend fun translate(generation: Long, language: String, parts: List<String>) {
        for (part in parts) {
            if (!accepting.get() || gate.generation != generation) return
            status = "正在离线翻译…"
            val sourceLine = TranslationLine(language, part)
            val targets = options.targets.filterNot { it.equals(language, true) }
            val lines = work(generation) {
                targets.mapNotNull { target ->
                    val text = try { withTimeoutOrNull(TRANSLATE_MS) { translator.translate(sourceLine, target) } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                    text?.takeIf(String::isNotBlank)?.let { TranslationLine(target, it) }
                }
            } ?: return
            if (!accepting.get() || gate.generation != generation) return
            val result = runCatching {
                PagePlanner.plan(listOf(TranslatedSentence(sourceLine, lines)), options.showOriginal, options.labels)
            }.getOrDefault(emptyList())
            if (!accepting.get() || gate.generation != generation) return
            pages = result
            publishedGeneration = generation
            status = when {
                result.isEmpty() && targets.isEmpty() -> "识别语种已是目标语种。开启显示原文后可查看。"
                result.isEmpty() -> "没有生成可显示的译文。"
                lines.size != targets.size -> "部分目标语种没有生成译文。"
                else -> "离线结果仅在这台手机上显示。"
            }
        }
    }

    private suspend fun <T> work(generation: Long, body: suspend () -> T): T? = supervisorScope {
        if (!accepting.get() || gate.generation != generation) return@supervisorScope null
        activeGeneration = generation
        val task = async(start = CoroutineStart.LAZY) { body() }
        work = task
        try {
            task.await().takeIf { accepting.get() && gate.generation == generation }
        } catch (e: CancellationException) {
            if (accepting.get() && gate.generation != generation) null else throw e
        } catch (_: Exception) {
            null
        } finally {
            task.cancel()
            if (work === task) work = null
        }
    }

    companion object {
        private val captureLock = Mutex()
        private const val STARTING = "正在启动手机麦克风…"
        private const val RESYNC = "开麦状态已失效，请先在游戏中关麦。"
        private const val RECOGNIZE_MS = 15_000L
        private const val TRANSLATE_MS = 12_000L
        private fun nowMs() = System.nanoTime() / 1_000_000L

        /** Initial 16 kHz PCM energy thresholds. Applied only after the game gate admits a frame. */
        private fun classify(pcm: ShortArray): Vad {
            var sum = 0L
            var peak = 0
            for (sample in pcm) {
                val level = abs(sample.toInt())
                sum += level.toLong() * level
                peak = maxOf(peak, level)
            }
            return when {
                sum >= pcm.size * 450L * 450 && peak >= 900 -> Vad.SPEECH
                sum >= pcm.size * 150L * 150 && peak >= 300 -> Vad.WEAK
                else -> Vad.SILENCE
            }
        }
    }
}
