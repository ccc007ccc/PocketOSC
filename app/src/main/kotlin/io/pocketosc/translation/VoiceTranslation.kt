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

internal const val ONLINE_TRANSLATING = "云端翻译中…"

/** One explicitly started caption source. UI state and worker queues share the session dispatcher. */
internal class VoiceTranslation(
    private val scope: CoroutineScope,
    private val source: AudioSource,
    private val recognizer: Recognizer,
    private val translator: Translator,
    private val options: TranslationOptions,
    private val onCaption: (Long, Long, List<String>) -> Unit = { _, _, _ -> },
    private val onCaptionInvalidated: (Long) -> Unit = {},
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onlineSpeech: Boolean = false,
    private val onlineText: Boolean = false,
    onOnlineError: () -> Unit = {},
    private val onFailure: (String) -> Unit,
) {
    private val speechRetry = OnlineRetry(onOnlineError)
    private val textRetry = OnlineRetry(onOnlineError)
    var status by mutableStateOf("")
        private set
    var pages by mutableStateOf<List<TranslationPage>>(emptyList())
        private set
    var stream by mutableStateOf(VoiceStreamView())
        private set
    // Only these two fixed recovery notices can cross into the controller, never raw results.
    val onlineNotice get() = status.takeIf { it == ONLINE_RETRYING || it == ONLINE_SKIPPED }.orEmpty()
    var captureReady by mutableStateOf(false)
        private set
    var inputSilenced by mutableStateOf(false)
        private set
    var gameMic by mutableStateOf(GameMic.OFF)
        private set
    /** Local UI only. Neither microphone levels nor unpublished text leave the phone. */
    var level by mutableFloatStateOf(0f)
        private set
    var transcript by mutableStateOf("")
        private set
    var captionCapturedAt = 0L
        private set
    private var recognitionWork: Deferred<*>? = null
    private var translationWork: Deferred<*>? = null
    private val accepting = AtomicBoolean(false)
    private val queuedSamples = AtomicInteger(0)
    private sealed interface Event {
        val generation: Long
        data class Segment(val audio: SpeechInput) : Event {
            override val generation get() = audio.generation
        }
        data class Boundary(override val generation: Long) : Event
    }
    private val queue = Channel<Event>(12, onUndeliveredElement = ::discard)
    private data class Update(val generation: Long, val block: VoiceBlocks.Block)
    private data class Published(val generation: Long, val block: Long, val count: Int)
    private var published: Published? = null
    private var dropped: Published? = null
    private var activeUpdate: Update? = null

    // Recognition and translation use separate workers. These snapshots share a dispatcher
    // and only the latest unpublished update per block is useful to the translation worker.
    private val pending = linkedMapOf<Long, Update>()
    private val wakeTranslation = Channel<Unit>(Channel.CONFLATED)
    private val caption = RollingVoiceCaption(options)
    private var capture: Job? = null
    private var process: Job? = null
    private var translate: Job? = null
    private var watchdog: Job? = null
    private var pollGame: Job? = null
    private val sourceReady = AtomicBoolean(false)
    private val meter = SpeechMeter()
    private fun onAudio(audio: SpeechInput) {
        queuedSamples.addAndGet(audio.reservedSamples)
        enqueue(Event.Segment(audio))
    }

    private val gate: MicGate = MicGate(source, nowMs, vad = meter::accept, onSegment = ::onAudio,
        onSilence = { enqueue(Event.Boundary(it)) }, onCancel = ::invalidate,
        onStream = if (recognizer is FrameRecognizer) ::onAudio else null, preferPauses = !onlineSpeech)
    private var recognitionGeneration = 0L
    private var transcriptGeneration = 0L
    private var statusGeneration = 0L

    fun openWindow() = gate.openWindow()

    /** On main after foreground service promotion; the blocking capture operations run on IO. */
    fun start(readGameMute: (suspend () -> Boolean?)? = null) {
        check(process == null && accepting.compareAndSet(false, true))
        gate.start(readGameMute != null)
        gameMic = gate.gameMic
        if (readGameMute != null) pollGame = scope.launch {
            while (accepting.get()) {
                val requested = nowMs()
                val muted = readGameMute()
                ensureActive()
                gate.observe(muted, requested)
                gameMic = gate.gameMic
                if (gameMic != GameMic.OPEN) meter.reset()
                val interval = when (gameMic) {
                    GameMic.OPEN -> 150L
                    GameMic.MUTED -> 250L
                    else -> 500L
                }
                delay((interval - (nowMs() - requested)).coerceAtLeast(40L))
            }
        }
        status = STARTING
        process = scope.launch { recognize() }
        translate = scope.launch { translate() }
        capture = scope.launch {
            val failure = try {
                withContext(Dispatchers.IO) {
                    voiceCaptureLock.withLock {
                        ensureActive()
                        if (!accepting.get()) return@withLock
                        try {
                            source.open()
                            ensureActive()
                            if (!accepting.get()) return@withLock
                            while (accepting.get()) {
                                ensureActive()
                                if (!gate.read()) break
                                sourceReady.set(true)
                            }
                        } finally {
                            sourceReady.set(false)
                            gate.stop()
                            source.close()
                        }
                    }
                }
                "录音已中断或输入设备已变化，请重新启动。"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { "手机麦克风不可用，请检查权限和系统麦克风开关。" }
            if (accepting.get()) {
                stop()
                onFailure(failure)
            }
        }
        watchdog = scope.launch {
            while (accepting.get()) {
                if (readGameMute != null) {
                    gate.expire()
                    gameMic = gate.gameMic
                }
                inputSilenced = gate.inputSilenced
                captureReady = sourceReady.get() && !inputSilenced
                level = if (captureReady) meter.level else 0f
                if (status == STARTING && captureReady) status = ""
                delay(75)
            }
        }
    }

    /** Explicit chat interrupts every stage, including audio buffered before the manual message. */
    fun manualPriority() {
        if (accepting.get()) gate.reset()
    }

    /** A dropped revision must never become the prefix of a later caption. */
    fun discardUnsent(generation: Long) {
        val previous = published?.takeIf { it.generation == generation } ?: return
        dropped = previous
        clearCaption()
        val updating = activeUpdate ?: return
        if (updating.generation == generation && updating.block.id == previous.block) {
            if (updating.block.source.size > previous.count && previous.block !in pending) {
                pending[previous.block] = updating
                wakeTranslation.trySend(Unit)
            }
            // Keep the cloud request for a newer sentence. Its dropped prefix is removed below.
            if (!onlineText) translationWork?.cancel()
        }
    }

    /** Invoked on IO after encoding and binding the game packet. */
    fun sendIfCurrent(generation: Long, isLatest: () -> Boolean, send: () -> Unit): Boolean =
        accepting.get() && gate.deliver(generation) {
            if (!accepting.get() || !isLatest()) false else { send(); true }
        }

    fun stop() {
        if (!accepting.getAndSet(false)) return
        gate.stop()
        watchdog?.cancel()
        pollGame?.cancel()
        gameMic = GameMic.OFF
        capture?.cancel()
        process?.cancel()
        translate?.cancel()
        recognitionWork?.cancel()
        translationWork?.cancel()
        queue.cancel()
        wakeTranslation.cancel()
        pending.clear()
        activeUpdate = null
        dropped = null
        level = 0f
        captureReady = false
        inputSilenced = false
        transcript = ""
        clearCaption()
        status = ""
    }

    private fun clearCaption() {
        published = null
        captionCapturedAt = 0L
        caption.clear()
        stream = VoiceStreamView()
        pages = emptyList()
    }

    private fun invalidate(cancelled: Long) {
        // The gate serializes all producers. A newer generation cannot enqueue audio yet.
        meter.reset()
        while (true) discard(queue.tryReceive().getOrNull() ?: break)
        scope.launch {
            if (recognitionGeneration == cancelled) recognitionWork?.cancel()
            if (activeUpdate?.generation == cancelled) translationWork?.cancel()
            pending.values.removeAll { it.generation == cancelled }
            if (published?.generation == cancelled) clearCaption()
            if (dropped?.generation == cancelled) dropped = null
            if (transcriptGeneration == cancelled) transcript = ""
            if (statusGeneration == cancelled) status = ""
            onCaptionInvalidated(cancelled)
        }
    }

    private fun showWork(generation: Long, message: String) {
        if (!current(generation)) return
        statusGeneration = generation
        status = message
    }

    private fun discard(event: Event) {
        if (event is Event.Segment) {
            event.audio.release()
            queuedSamples.addAndGet(-event.audio.reservedSamples)
        }
    }

    private fun enqueue(event: Event) {
        if (!accepting.get()) {
            discard(event)
        } else if (queuedSamples.get() > 16 * 16_000 || queue.trySend(event).isFailure) {
            discard(event)
            // Discard a full backlog and keep capturing the current conversation.
            if (!accepting.get()) return
            val next = gate.reset() ?: return
            scope.launch { showWork(next, SKIPPED) }
        }
    }

    private suspend fun recognize() {
        var assembler = SentenceAssembler()
        var blocks = VoiceBlocks()
        var generation = 0L
        var language = "und"
        var startMs = 0L
        var endMs = 0L
        fun submit(parts: List<String>) {
            for (part in parts) {
                val updates = blocks.appendAll(TranslationLine(language, part), startMs, endMs)
                if (updates.isEmpty()) showWork(generation, "识别文字包含过长的单个字符，本句未发送。")
                updates.forEach { offer(generation, it) }
            }
        }
        fun finish() {
            submit(assembler.flush())
            blocks.close()?.let { offer(generation, it) }
        }
        while (true) {
            val event = if (assembler.awaitingFragment) withTimeoutOrNull(350) { queue.receive() } else queue.receive()
            if (event == null) {
                if (current(generation)) submit(assembler.tick(nowMs())) else assembler = SentenceAssembler()
                continue
            }
            try {
                if (!current(event.generation)) continue
                if (generation != event.generation) {
                    generation = event.generation
                    blocks = VoiceBlocks()
                    assembler = SentenceAssembler()
                }
                when (event) {
                    is Event.Boundary -> finish()
                    is Event.Segment -> {
                        val audio = event.audio
                        if (!fresh(audio.endMs)) {
                            finish()
                            showWork(generation, SKIPPED)
                            continue
                        }
                        if (translationWork == null) showWork(generation, when {
                            recognizer is ExtensionRecognizerAdapter -> "扩展识别中…"
                            onlineSpeech -> "云端语音识别中…"
                            else -> "正在离线识别…"
                        })
                        val onPartial: (TranslationLine) -> Unit = { candidate ->
                            if (current(generation) && fresh(audio.endMs)) {
                                cleanTranscript(candidate.text).takeIf { it.isNotBlank() && it.hasSpeech() }?.let {
                                    transcriptGeneration = generation
                                    transcript = it
                                }
                            }
                        }
                        val line = work(generation, recognition = true) {
                            if (onlineSpeech && audio !is SpeechStream) request(speechRetry, generation, audio.endMs) {
                                recognizer.recognize(audio, onPartial)
                            } else withTimeoutOrNull(remaining(audio.endMs)) {
                                recognizer.recognize(audio, onPartial)
                            }
                        }
                        if (!current(generation)) continue
                        val clean = line?.text?.let(::cleanTranscript)
                        if (line == null || clean.isNullOrBlank() || !clean.hasSpeech() || !fresh(audio.endMs)) {
                            // Never strip an apparent overlap across a blank, failed or expired recognition.
                            finish()
                            if (translationWork == null) showWork(generation, when {
                                line == null && speechRetry.failing -> ONLINE_SKIPPED
                                !fresh(audio.endMs) -> SKIPPED
                                else -> "未识别出语音，或识别超时。"
                            })
                            continue
                        }
                        transcriptGeneration = generation
                        transcript = clean
                        if (line.language != language) submit(assembler.flush())
                        language = line.language
                        startMs = audio.startMs + audio.overlapMs
                        endMs = audio.endMs
                        val sentences = assembler.accept(line.text, endMs, audio.overlapMs > 0)
                        if (audio.reason == AudioSegment.End.HARD_LIMIT) assembler.onSpeechStart(endMs)
                        if (sentences.isEmpty() && translationWork == null) {
                            showWork(generation, if (assembler.awaitingFragment) "等待下一句…" else "没有识别出有效文字。")
                        }
                        submit(sentences)
                    }
                }
            } finally { discard(event) }
        }
    }

    private fun current(generation: Long) = accepting.get() && gate.current(generation)

    private fun remaining(endMs: Long) = VoiceCaptionDelivery.MAX_AGE_MS - (nowMs() - endMs).coerceAtLeast(0)
    private fun fresh(endMs: Long) = remaining(endMs) > 0

    private suspend fun <T : Any> request(retry: OnlineRetry, generation: Long, endMs: Long, call: suspend () -> T): T =
        retry.run(remainingMs = {
            if (!current(generation)) throw CancellationException("Caption superseded")
            remaining(endMs)
        }, retrying = { showWork(generation, ONLINE_RETRYING) }, request = call)

    private fun offer(generation: Long, block: VoiceBlocks.Block) {
        if (!current(generation) || !fresh(block.endMs)) return
        pending[block.id] = Update(generation, block)
        while (pending.size > MAX_BLOCKS_QUEUED) pending.remove(pending.keys.first())
        val active = activeUpdate
        if (active != null && active.generation == generation &&
            (!fresh(active.block.endMs) || active.outpaced() || !onlineText && active.block.id == block.id &&
                !active.block.closed && block.closed && block.source.size - active.skip() > 1)) {
            // Prefer a complete context or a queue full of newer speech to a slow draft.
            translationWork?.cancel()
        }
        wakeTranslation.trySend(Unit)
    }

    private fun Update.outpaced() = pending.size >= MAX_BLOCKS_QUEUED &&
        pending.values.all { it.generation == generation && it.block.id > block.id }

    private fun Update.skip(): Int = dropped?.takeIf {
        it.generation == generation && it.block == block.id
    }?.count ?: 0

    private suspend fun translate() {
        var previous: Update? = null
        var previousSkip = 0
        val parts = mutableListOf<TranslatedSentence>()
        while (true) {
            val update = pending.entries.firstOrNull()?.let { pending.remove(it.key) }
            if (update == null) {
                wakeTranslation.receive()
                continue
            }
            val (generation, block) = update
            if (!current(generation)) continue
            if (!fresh(block.endMs)) {
                showWork(generation, SKIPPED)
                continue
            }
            val skip = maxOf(update.skip(), block.captureEnds.indexOfFirst(::fresh))
            if (skip >= block.source.size) continue
            if (previous?.generation != generation || previous.block.id != block.id || skip < previousSkip) {
                parts.clear()
            } else if (skip > previousSkip) {
                // The source only grows within a block. Keep translations of its still-fresh suffix.
                parts.subList(0, minOf(parts.size, skip - previousSkip)).clear()
            }
            previous = update
            previousSkip = skip
            activeUpdate = update
            try {
                val source = block.source.drop(skip)
                // Only a known local refinement can safely submit the whole paragraph again.
                if (!onlineText && translator !is ExtensionTranslatorAdapter && block.closed && source.size > 1) {
                    showWork(generation, "正在按上下文复译…")
                    if (published?.generation == generation && published?.block == block.id) {
                        stream = stream.copy(phase = VoiceStreamPhase.REFINING)
                    }
                    val context = block.context(skip)
                    val refined = translateLine(generation, context, block.endMs) ?: continue
                    val complete = completeRefinement(options.targets, source, refined, parts)
                    publish(update, skip, listOf(complete), VoiceStreamPhase.FINAL)
                    continue
                }

                for (line in source.drop(parts.size)) {
                    if (!current(generation) || skip < update.skip() || update.outpaced() ||
                        pending[block.id]?.block?.closed == true) break
                    showWork(generation, when {
                        translator is ExtensionTranslatorAdapter -> EXTENSION_TRANSLATING
                        onlineText -> ONLINE_TRANSLATING
                        else -> "正在离线翻译…"
                    })
                    val result = translateLine(generation, line, block.captureEnds[skip + parts.size]) ?: break
                    parts += result
                    if (!block.closed) publish(update, skip, parts, VoiceStreamPhase.PARTIAL)
                }
                if (block.closed && parts.size == source.size) {
                    publish(update, skip, parts, VoiceStreamPhase.FINAL)
                }
            } finally {
                activeUpdate = null
                if (!fresh(block.endMs)) showWork(generation, if (textRetry.failing) ONLINE_SKIPPED else SKIPPED)
            }
        }
    }

    private suspend fun translateLine(generation: Long, source: TranslationLine, endMs: Long): TranslatedSentence? =
        work(generation, recognition = false) {
            // All languages share one capture deadline, including time already spent in ASR.
            val lines = mutableListOf<TranslationLine>()
            for (target in options.targets) {
                if (target.equals(source.language, true)) continue
                val text = try {
                    val translated = if (onlineText && translator !is ExtensionTranslatorAdapter) request(textRetry, generation, endMs) {
                        translator.translate(source, target)
                    } else withTimeoutOrNull(remaining(endMs)) { translator.translate(source, target) }
                    translated?.let(PagePlanner::normalize)
                } catch (e: CancellationException) { throw e }
                catch (failure: OnlineException) {
                    if (!failure.temporary) throw failure
                    // Keep successful targets. Record even an empty result so a later revision
                    // or the closing boundary cannot restart this failed sentence.
                    if (lines.isEmpty()) showWork(generation, ONLINE_SKIPPED)
                    break
                }
                catch (failure: ExtensionUnavailableException) { throw failure }
                catch (failure: SharedModelFailure) { if (failure.requestOnly) null else throw failure }
                catch (_: Exception) { null }
                if (!text.isNullOrBlank()) lines += TranslationLine(target, text)
            }
            TranslatedSentence(source, lines)
        }

    private suspend fun publish(update: Update, skip: Int, sentences: List<TranslatedSentence>, phase: VoiceStreamPhase) {
        val (generation, block) = update
        // A failed cloud sentence must not renew an older caption or expose the failed original.
        fun missing(part: TranslatedSentence) = part.translations.isEmpty() &&
            options.targets.any { !it.equals(part.source.language, true) }
        val through = if (onlineText) sentences.indexOfLast { !missing(it) } + 1 else sentences.size
        if (through == 0) return
        val count = if (!onlineText && phase == VoiceStreamPhase.FINAL) block.source.size else skip + through
        val skippedTail = through < sentences.size
        if (skippedTail && published == Published(generation, block.id, count)) return
        val ready = if (onlineText) sentences.take(through).filterNot(::missing) else sentences
        val capturedAt = block.captureEnds[count - 1]
        fun valid() = current(generation) && fresh(capturedAt) && update.skip() <= skip && !update.outpaced() &&
            !(phase == VoiceStreamPhase.PARTIAL && pending[block.id]?.block?.closed == true)
        if (!valid()) return
        val result = withContext(Dispatchers.Default) { formatVoice(ready, options, caption) }
        if (!valid()) return
        // Rolling text belongs to one live context. Never append unconfirmed rows from older blocks.
        if (published?.generation != generation || published?.block != block.id) clearCaption()
        pages = result.pages
        showWork(generation, if (skippedTail) ONLINE_SKIPPED else result.notice)
        if (pages.isEmpty()) {
            stream = stream.copy(phase = phase)
            return
        }
        caption.replace(block.id, result.rows)
        published = Published(generation, block.id, count)
        captionCapturedAt = capturedAt
        stream = VoiceStreamView(caption.text, phase)
        val outgoing = if (phase == VoiceStreamPhase.FINAL && ready.size == 1 &&
            pages.size in 2..VoiceCaptionDelivery.MAX_PAGES) pages.map { it.text } else listOf(caption.text)
        onCaption(generation, block.id, outgoing)
    }

    private suspend fun <T> work(generation: Long, recognition: Boolean, body: suspend () -> T): T? = supervisorScope {
        if (!current(generation)) return@supervisorScope null
        val task = async(start = CoroutineStart.LAZY) { body() }
        if (recognition) {
            recognitionGeneration = generation
            recognitionWork = task
        } else {
            translationWork = task
        }
        try {
            task.await().takeIf { current(generation) }
        } catch (e: CancellationException) {
            // A cancelled child must not terminate the long-lived worker. Session
            // cancellation, on the other hand, always propagates out of the worker.
            ensureActive()
            null
        } catch (_: ExtensionUnavailableException) {
            if (current(generation)) { stop(); onFailure(EXTENSION_FAILED) }
            null
        } catch (failure: SharedModelFailure) {
            if (!failure.requestOnly && current(generation)) { stop(); onFailure(SHARED_FAILED) }
            null
        } catch (failure: OnlineException) {
            if (current(generation) && !failure.temporary && !(recognition && failure.reason == OnlineError.NO_SPEECH)) {
                // Stop before notifying the owner. A second queued clip must not launch another request.
                stop()
                onFailure(failure.notice(recognition))
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            task.cancel()
            if (recognitionWork === task) recognitionWork = null
            if (translationWork === task) translationWork = null
        }
    }

    companion object {
        private const val ONLINE_RETRYING = "在线服务连接不稳，正在重试…"
        private const val ONLINE_SKIPPED = "在线服务暂时不可用，已跳过这句。继续聆听。"
        private const val STARTING = "正在启动手机麦克风…"
        private const val SKIPPED = "已跳过积压的语音，继续聆听。"
        private const val MAX_BLOCKS_QUEUED = 3
    }
}
