package io.pocketfbt.translation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketfbt.VoiceCaptionDelivery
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
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Owns one explicitly started recording and produces captions for its locked game target. */
internal class VoiceTranslation(
    private val scope: CoroutineScope,
    private val source: AudioSource,
    private val recognizer: Recognizer,
    private val translator: Translator,
    private val options: TranslationOptions,
    gateMode: MicGate.Mode = MicGate.Mode.CHANGES_ONLY,
    private val onCaption: (Long, Long, List<String>) -> Unit = { _, _, _ -> },
    private val onCaptionInvalidated: (Long) -> Unit = {},
    private val onFailure: (String) -> Unit,
) {
    var state by mutableStateOf(MicGate.State.STOPPED)
        private set
    var status by mutableStateOf("")
        private set
    var pages by mutableStateOf<List<TranslationPage>>(emptyList())
        private set
    var stream by mutableStateOf(VoiceStreamView())
        private set
    private var recognitionWork: Deferred<*>? = null
    private var translationWork: Deferred<*>? = null
    private val accepting = AtomicBoolean(false)
    private val queuedSamples = AtomicInteger(0)
    private sealed interface Event {
        val generation: Long
        val turn: Long
        data class Segment(val audio: AudioSegment) : Event {
            override val generation get() = audio.generation
            override val turn get() = audio.turnId
        }
        data class Boundary(override val generation: Long, override val turn: Long) : Event
    }
    private val queue = Channel<Event>(12, onUndeliveredElement = ::discard)
    private data class Update(val generation: Long, val block: VoiceBlocks.Block)

    // Recognition and translation use separate workers. These snapshots share a dispatcher
    // and only the latest unpublished update per block is useful to the translation worker.
    private val pending = linkedMapOf<Long, Update>()
    private val wakeTranslation = Channel<Unit>(Channel.CONFLATED)
    private val caption = RollingVoiceCaption(options)
    private var capture: Job? = null
    private var process: Job? = null
    private var translate: Job? = null
    private var watchdog: Job? = null
    private val captureReady = AtomicBoolean(false)
    private val gate = MicGate(source, ::nowMs, ::classify, { segment ->
        queuedSamples.addAndGet(segment.pcm.size)
        enqueue(Event.Segment(segment))
    }, onCancel = { cancelled ->
        // All producers are serialized by MicGate. Nothing from a newer generation is queued yet.
        while (true) discard(queue.tryReceive().getOrNull() ?: break)
        scope.launch {
            if (!accepting.get()) return@launch
            if (recognitionGeneration == cancelled) recognitionWork?.cancel()
            if (translationGeneration == cancelled) translationWork?.cancel()
            pending.values.removeAll { it.generation == cancelled }
            if (publishedGeneration == cancelled) clearCaption()
            if (statusGeneration == cancelled) status = ""
            onCaptionInvalidated(cancelled)
            showResync()
        }
    }, mode = gateMode,
        ownsSource = false,
        onTurnClosed = { generation, turn -> enqueue(Event.Boundary(generation, turn)) },
        onSpeechSilence = { generation, turn -> enqueue(Event.Boundary(generation, turn)) })
    private var recognitionGeneration = 0L
    private var translationGeneration = 0L
    private var publishedGeneration = 0L
    private var statusGeneration = 0L

    /** On main after foreground service promotion; the blocking capture operations run on IO. */
    fun start() {
        check(accepting.compareAndSet(false, true))
        // The game can reply as soon as the receiver is advertised, including during source.open().
        gate.start()
        state = gate.state
        status = STARTING
        process = scope.launch { recognize() }
        translate = scope.launch { translate() }
        capture = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    voiceCaptureLock.withLock {
                        ensureActive()
                        if (!accepting.get()) return@withLock
                        try {
                            source.open()
                            ensureActive()
                            if (!accepting.get()) return@withLock
                            captureReady.set(true)
                            while (accepting.get() && gate.state != MicGate.State.STOPPED) {
                                ensureActive()
                                gate.read()
                            }
                        } finally {
                            captureReady.set(false)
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
                if ((status == STARTING && captureReady.get()) ||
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

    fun verifiedSignal(signals: List<MicSignal>, receivedMs: Long) {
        if (accepting.get()) gate.verifiedSignals(signals, receivedMs)
    }

    /** Invoked on IO after encoding and binding the game packet. */
    fun sendIfCurrent(generation: Long, isLatest: () -> Boolean, send: () -> Unit): Boolean =
        accepting.get() && gate.deliver(generation) {
            if (!accepting.get() || !isLatest()) false else { send(); true }
        }

    fun stop() {
        accepting.set(false)
        watchdog?.cancel()
        capture?.cancel()
        process?.cancel()
        translate?.cancel()
        recognitionWork?.cancel()
        translationWork?.cancel()
        queue.cancel()
        wakeTranslation.cancel()
        pending.clear()
        gate.stop()
        state = MicGate.State.STOPPED
        clearCaption()
        status = ""
    }

    private fun clearCaption() {
        caption.clear()
        stream = VoiceStreamView()
        pages = emptyList()
    }

    private fun showResync() {
        if (gate.state == MicGate.State.WAITING_FOR_STATUS && status != STARTING) status = RESYNC
    }

    private fun showWork(generation: Long, message: String) {
        if (!current(generation)) return
        statusGeneration = generation
        status = message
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

    private suspend fun recognize() {
        var assembler = SentenceAssembler()
        var blocks = VoiceBlocks()
        var generation = 0L
        var turn = 0L
        var language = "und"
        var startMs = 0L
        var endMs = 0L
        fun submit(parts: List<String>) {
            for (part in parts) {
                val line = TranslationLine(language, part)
                if (blocks.willExceed(line, endMs)) blocks.close()?.let { offer(generation, it) }
                offer(generation, blocks.append(line, startMs))
            }
        }
        fun finish() {
            submit(assembler.flush())
            blocks.close()?.let { offer(generation, it) }
        }
        while (true) {
            val event = if (assembler.awaitingFragment) withTimeoutOrNull(350) { queue.receive() } else queue.receive()
            if (event == null) {
                if (current(generation)) submit(assembler.flush()) else assembler = SentenceAssembler()
                continue
            }
            try {
                if (!current(event.generation)) continue
                if (generation != event.generation) {
                    generation = event.generation
                    blocks = VoiceBlocks()
                    assembler = SentenceAssembler()
                } else if (turn != event.turn) {
                    finish()
                    assembler = SentenceAssembler()
                }
                turn = event.turn
                when (event) {
                    is Event.Boundary -> finish()
                    is Event.Segment -> {
                        if (stream.text.isEmpty() && translationWork == null) showWork(generation, "正在离线识别…")
                        val line = work(generation, recognition = true) {
                            withTimeoutOrNull(RECOGNIZE_MS) { recognizer.recognize(event.audio) }
                        }
                        if (line == null) {
                            if (translationWork == null) showWork(generation, "未识别出语音，或识别超时。")
                            continue
                        }
                        if (line.language != language) submit(assembler.flush())
                        language = line.language
                        startMs = event.audio.startMs + event.audio.overlapMs
                        endMs = event.audio.endMs
                        submit(assembler.accept(line.text, nowMs(), event.audio.overlapMs > 0))
                    }
                }
            } finally { discard(event) }
        }
    }

    private fun current(generation: Long) = accepting.get() && gate.mayFinish(generation)

    private fun offer(generation: Long, block: VoiceBlocks.Block) {
        if (!current(generation)) return
        pending[block.id] = Update(generation, block)
        while (pending.size > MAX_BLOCKS_QUEUED) pending.remove(pending.keys.first())
        wakeTranslation.trySend(Unit)
    }

    private suspend fun translate() {
        var previous: Update? = null
        val parts = mutableListOf<TranslatedSentence>()
        while (true) {
            val update = pending.entries.firstOrNull()?.let { pending.remove(it.key) }
            if (update == null) {
                wakeTranslation.receive()
                continue
            }
            val (generation, block) = update
            if (!current(generation)) continue
            if (previous?.generation != generation || previous?.block?.id != block.id) parts.clear()
            previous = update
            if (block.closed && block.source.size > 1) {
                val source = block.context()
                showWork(generation, "正在按上下文复译…")
                if (publishedGeneration != generation) clearCaption()
                stream = stream.copy(phase = VoiceStreamPhase.REFINING)
                publishedGeneration = generation
                val refined = translateLine(generation, source) ?: continue
                // Preserve completed part translations for any target that failed the second pass.
                val allLines = options.targets.mapNotNull { target ->
                    refined.translations.firstOrNull { it.language == target } ?: parts.mapNotNull { part ->
                        part.translations.firstOrNull { it.language == target }?.text
                    }.takeIf { it.isNotEmpty() }?.let { TranslationLine(target, it.reduce(::joinSpeech)) }
                }
                publish(generation, block.id, listOf(refined.copy(translations = allLines)), VoiceStreamPhase.FINAL)
                continue
            }

            for (source in block.source.drop(parts.size)) {
                if (!current(generation) || pending[block.id]?.block?.closed == true) break
                showWork(generation, "正在离线翻译…")
                val result = translateLine(generation, source) ?: break
                parts += result
                publish(generation, block.id, parts,
                    if (block.closed) VoiceStreamPhase.FINAL else VoiceStreamPhase.PARTIAL)
            }
            if (block.closed && parts.size == block.source.size) {
                publish(generation, block.id, parts, VoiceStreamPhase.FINAL)
            }
        }
    }

    private suspend fun translateLine(generation: Long, source: TranslationLine): TranslatedSentence? =
        work(generation, recognition = false) {
            val lines = options.targets.filterNot { it.equals(source.language, true) }.mapNotNull { target ->
                val text = try { withTimeoutOrNull(TRANSLATE_MS) { translator.translate(source, target) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                text?.takeIf(String::isNotBlank)?.let { TranslationLine(target, it) }
            }
            TranslatedSentence(source, lines)
        }

    private fun publish(generation: Long, block: Long, sentences: List<TranslatedSentence>, phase: VoiceStreamPhase) {
        if (!current(generation)) return
        val result = runCatching { PagePlanner.plan(sentences, options.showOriginal, options.labels) }.getOrNull()
        if (!current(generation)) return
        if (publishedGeneration != generation) clearCaption()
        val translatable = sentences.filter { sentence -> sentence.translations.isNotEmpty() ||
            options.showOriginal && options.targets.any { it.equals(sentence.source.language, true) }
        }
        if (!result.isNullOrEmpty()) {
            pages = result
        }
        if (translatable.isNotEmpty()) {
            val ready = if (translatable == sentences) result else runCatching {
                PagePlanner.plan(translatable, options.showOriginal, options.labels)
            }.getOrNull()
            if (!ready.isNullOrEmpty()) {
                caption.update(block, translatable)
                val outgoing = if (phase == VoiceStreamPhase.FINAL && translatable.size == 1 &&
                    ready.size in 2..VoiceCaptionDelivery.MAX_PAGES) ready.map { it.text } else listOf(caption.text)
                onCaption(generation, block, outgoing)
            }
        }
        publishedGeneration = generation
        stream = VoiceStreamView(caption.text, phase)
        showWork(generation, when {
            result.isNullOrEmpty() && sentences.all { it.source.language in options.targets } ->
                "识别语种已是目标语种。开启显示原文后可查看。"
            result.isNullOrEmpty() -> "没有生成可显示的译文。"
            sentences.any { part -> options.targets.any { it != part.source.language && part.translations.none { line -> line.language == it } } } ->
                "部分目标语种没有生成译文。"
            else -> ""
        })
    }

    private suspend fun <T> work(generation: Long, recognition: Boolean, body: suspend () -> T): T? = supervisorScope {
        if (!current(generation)) return@supervisorScope null
        val task = async(start = CoroutineStart.LAZY) { body() }
        if (recognition) {
            recognitionGeneration = generation
            recognitionWork = task
        } else {
            translationGeneration = generation
            translationWork = task
        }
        try {
            task.await().takeIf { current(generation) }
        } catch (e: CancellationException) {
            if (accepting.get() && gate.generation != generation) null else throw e
        } catch (_: Exception) {
            null
        } finally {
            task.cancel()
            if (recognitionWork === task) recognitionWork = null
            if (translationWork === task) translationWork = null
        }
    }

    companion object {
        private const val STARTING = "正在启动手机麦克风…"
        private const val RESYNC = "游戏麦克风状态待确认，已暂停字幕。"
        private const val RECOGNIZE_MS = 15_000L
        private const val TRANSLATE_MS = 12_000L
        private const val MAX_BLOCKS_QUEUED = 3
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
