package io.pocketosc.chat

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.core.content.edit
import io.pocketosc.network.OscSettings
import io.pocketosc.quest.QuestMonitor
import io.pocketosc.translation.*
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class Delivery { DRAFT, POST, REPEAT }
internal interface LiveSpeech : AutoCloseable {
    val preview: SpeechPreview
    fun offer(draft: ManualDraft)
    suspend fun needsFinal(message: PlannedMessage, sound: Boolean): Boolean
}

internal data class SentMessage(val id: Long, val text: String)

/** Captures a destination and an input snapshot for the entire send. Drafts and history stay in memory. */
internal class ChatSession(
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val monitor: QuestMonitor,
    private val osc: OscSettings,
    private val processor: TextProcessor = TextProcessor { it },
    private val translator: HyTranslator? = null,
    private val installed: () -> Boolean = { false },
    private val allowed: () -> Boolean = { true },
    private val inferenceReserved: () -> Boolean = { false },
    private val voiceActive: () -> Boolean = { false },
    private val dictationActive: () -> Boolean = { false },
    private val manualPriority: (Long) -> Unit = {},
    private val changed: () -> Unit
) {
    var input by mutableStateOf(ChatText(
        telemetry = prefs.getBoolean("useTelemetry", false),
        template = prefs.getString("template", DEFAULT_TEMPLATE) ?: DEFAULT_TEMPLATE,
        seconds = prefs.getInt("interval", 5).takeIf { it in intervals } ?: 5,
        sound = prefs.getBoolean("sound", false)
    ))
        private set
    var revision by mutableLongStateOf(0L)
        private set
    var draftRevision by mutableLongStateOf(0L)
        private set
    var publishing by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var output by mutableStateOf("")
        private set
    var history by mutableStateOf<List<SentMessage>>(emptyList())
        private set
    private var liveEnabled by mutableStateOf(false)
    val live get() = liveEnabled
    var liveWeb by mutableStateOf(false)
        private set
    var livePreview by mutableStateOf("")
        private set
    var translate by mutableStateOf(false)
        private set
    var split by mutableStateOf(prefs.getBoolean("splitManual", false))
        private set
    var splitSeconds by mutableIntStateOf(prefs.getInt("splitSeconds", 5).takeIf { it in splitIntervals } ?: 5)
        private set
    var splitCycles by mutableIntStateOf(prefs.getInt("splitCycles", 1).takeIf { it in splitCycleRange } ?: 1)
        private set
    var translationLanguage by mutableStateOf(prefs.getString("manualLanguage", null)?.takeIf { it in mtLanguages } ?: "en")
        private set
    var showOriginal by mutableStateOf(prefs.getBoolean("manualOriginal", false))
        private set
    val translationLabel get() = mtLanguages.getValue(translationLanguage)
    val translationReady get() = translator != null && installed() && CpuNative.available
    var busyManual by mutableStateOf(false)
        private set
    var composing by mutableStateOf(false)
        private set
    var webLiveEpoch by mutableLongStateOf(0L)
        private set
    private var webLiveTicket: String? = null
    private var webLiveTimeout: Job? = null
    private var webLiveUntil = 0L
    private var pendingLive = false
    private val wire = Mutex()
    private val packetGate = Any()
    private suspend fun sendManualPage(
        address: InetSocketAddress, page: String, sound: Boolean, publish: Boolean = true,
        readingMs: Long = pageDurationMs(page),
        current: () -> Boolean = { true }, sendIfCurrent: ((() -> Unit) -> Boolean) = { send -> send(); true },
    ) {
        wire.withLock {
            if (!current()) throw CancellationException("Manual publication ended")
            check(allowed() && address == osc.target.endpoint)
            val sent = withContext(Dispatchers.IO) {
                Chatbox.send(address, page, publish, sound, {}) { send ->
                    // Stop and the last permission/target check share the actual socket boundary.
                    synchronized(packetGate) {
                        ensureActive()
                        check(allowed() && address == osc.target.endpoint)
                        if (!current()) false else sendIfCurrent(send)
                    }
                }
            }
            if (!sent) throw CancellationException("Manual publication ended")
            recordReadingTime(readingMs)
        }
    }
    private val manual = ManualDelivery(scope, { draft -> planManual(draft, translator) }, { draft, page, sound, reading ->
        sendManualPage(draft.address, page, sound, readingMs = reading)
    }, { text, status ->
        livePreview = text
        if (!locked) output = status
    }, mayPublishLive = { live && (!liveWeb || SystemClock.elapsedRealtime() < webLiveUntil) })
    val locked get() = publishing || sending
    /** A sent first page can be superseded while the target, options and models remain locked. */
    var pageTicket by mutableStateOf("")
        private set
    // While the carousel owns the submitted text, keep the editor free for a replacement.
    // An explicit stop may restore only a draft the user hasn't touched in the meantime.
    private data class PlayingDraft(val text: String, val revision: Long, val edit: Long)
    private var playingDraft: PlayingDraft? = null
    val pageRestoreRevision get() = restorableDraft()?.revision ?: -1L
    val interruptible get() = pageTicket.isNotEmpty()
    val blocksInput get() = locked && !interruptible
    val automaticChatAvailable get() = !voiceActive()
    private var chatReadableUntil = 0L
    val singlePageOptions get() = !live && !translate && textProblem(input.plain).isEmpty()
    val preview get() = input.render(monitor.reading)
    val problem get() = problemFor(input)
    fun problemFor(value: ChatText) = when {
        value.telemetry && !monitor.ready -> "连接 Quest 后即可发送监控数据。"
        value.telemetry && !monitor.fresh -> "等待新的头显数据。"
        !value.telemetry && translate && !translationReady -> "离线翻译不可用，请检查模型。"
        !value.telemetry && (split || translate) && value.plain.isNotBlank() && !malformedText(value.plain) -> ""
        else -> textProblem(value.render(monitor.reading))
    }
    private var job: Job? = null
    private var sendingTelemetry = false

    @JvmOverloads fun edit(value: ChatText, realtime: Boolean = false) {
        // A browser can start a broadcast between rendering a phone control and its click.
        if (input == value) return
        val previous = input
        if (locked && (!interruptible || value.telemetry || previous.copy(plain = value.plain) != value)) return
        if (composing && !value.telemetry && value.plain != previous.plain) return
        if (value.telemetry) composing = false
        if (value.telemetry && live) setLive(false)
        input = value
        revision++
        if (value.plain != previous.plain) draftRevision++
        if (!locked) output = ""
        if (live) {
            // Editing a template, a preference or the active editor is never a new
            // public keystroke, even if a browser submits the entire input snapshot.
            if (liveWeb && realtime && previous.plain != value.plain) refreshLive()
            else clearLiveUpdate()
        }
        if (previous.copy(plain = value.plain) != value) prefs.edit {
            putBoolean("useTelemetry", value.telemetry)
            putString("template", value.template)
            putInt("interval", value.seconds)
            putBoolean("sound", value.sound)
        }
    }

    // Browsing the other page is read-only. Only taking an editor or explicitly
    // sending from it can switch the active draft shared with the controller.
    fun takeEditor(telemetry: Boolean): Boolean {
        if (input.telemetry == telemetry) return true
        if (locked || dictationActive() || composing || live) return false
        edit(input.copy(telemetry = telemetry))
        return input.telemetry == telemetry
    }

    fun sendFrom(telemetry: Boolean, mode: Delivery): Boolean {
        val chosen = input.copy(telemetry = telemetry)
        if (locked && (!interruptible || telemetry || mode != Delivery.POST)) return false
        if (problemFor(chosen).isNotEmpty() || !takeEditor(telemetry)) return false
        return send(mode)
    }

    fun editManual(text: String, composing: Boolean) {
        if (locked && !busyManual || !takeEditor(false)) return
        if (composing) {
            this.composing = true
            pendingLive = false
            manual.update(null)
            return
        }
        if (editProblem(text).isNotEmpty()) return
        val changed = input.plain != text
        if (!changed && !this.composing) return
        this.composing = false
        if (changed) {
            input = input.copy(plain = text)
            revision++
            draftRevision++
        }
        if (!locked) output = ""
        if (live && !liveWeb && changed) refreshLive() else if (live) clearLiveUpdate()
    }

    fun cancelManualComposition() {
        if (!composing) return
        composing = false
        pendingLive = false
        manual.update(null)
    }

    fun speechDraft(text: String): ManualDraft? = osc.target.endpoint?.let {
        ManualDraft(revision, it, text, input.sound, split, translationLanguage.takeIf { translate }, showOriginal,
            splitSeconds, splitCycles)
    }

    private fun draft() = checkNotNull(speechDraft(input.plain))

    fun maySendSpeech(snapshot: ManualDraft) = !blocksInput && !live && !input.telemetry && !composing &&
        automaticChatAvailable && !inferenceReserved() && allowed() &&
        speechDraft(snapshot.text) == snapshot && (snapshot.language == null || translationReady)

    /** Owns provisional publication for one press, including its final-send handoff. */
    private inner class SpeechPublication(private val active: () -> Boolean, private val update: (String, String) -> Unit) : LiveSpeech {
        override val preview = SpeechPreview(translator)
        private val current = AtomicBoolean(true)
        private val sendGate = Any()
        // Written at the socket boundary even if cancellation precedes the resume on main.
        @Volatile private var last: ProvisionalPage? = null
        private fun publishing() = current.get() && active()
        private val queue = Channel<ManualDraft>(Channel.CONFLATED)
        private var pending: Job? = null
        private fun failed(error: Exception) {
            if (publishing()) update("", (error as? ManualProblem)?.reason ?: "实时翻译或发送失败。")
        }

        private val worker = scope.launch {
            for (draft in queue) {
                if (!publishing() || !maySendSpeech(draft)) continue
                try {
                    // Finish one translation while ASR coalesces new input. Publishing has a
                    // separate clock so an older ready page never holds up the next translation.
                    val (page, rolled) = preview.render(draft)
                    if (!publishing() || !maySendSpeech(draft)) continue
                    pending?.cancel()
                    update(page, if (rolled) "实时只更新末页 · 其他玩家可见" else "实时显示中 · 其他玩家可见")
                    if (last?.text == page) continue
                    pending = launch {
                        try { publish(draft, page) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (error: Exception) { failed(error) }
                    }
                } catch (cancel: CancellationException) { throw cancel }
                catch (error: Exception) { pending?.cancel(); failed(error) }
            }
        }

        private suspend fun publish(draft: ManualDraft, page: String) {
            val wait = MANUAL_LIVE_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastSpeechUpdate)
            if (wait > 0) delay(wait)
            currentCoroutineContext().ensureActive()
            if (!publishing() || !maySendSpeech(draft)) return
            // Local-only dictation and cancelled holds must leave a running page sequence alone.
            if (interruptible) cancelSend(restore = false)
            sendManualPage(draft.address, page, false,
                current = { publishing() && maySendSpeech(draft) },
                sendIfCurrent = { send ->
                    synchronized(sendGate) {
                        if (!publishing() || !maySendSpeech(draft)) false else {
                            send()
                            val time = SystemClock.elapsedRealtime()
                            last = ProvisionalPage(page, time)
                            lastSpeechUpdate = time
                            true
                        }
                    }
                })
        }

        override fun offer(draft: ManualDraft) {
            if (!current.get()) return
            // Plain text needs no model. Invalidate an older throttled packet as soon as we have the new words.
            if (draft.language == null) pending?.cancel()
            queue.trySend(draft)
        }

        override fun close() {
            if (!synchronized(sendGate) { current.getAndSet(false) }) return
            queue.cancel()
            worker.cancel()
            update("", "")
        }

        // A packet already being sent can finish while close runs. Read its receipt under the same mutex.
        override suspend fun needsFinal(message: PlannedMessage, sound: Boolean): Boolean {
            val sent = wire.withLock { last }
            val now = SystemClock.elapsedRealtime()
            if (!sound && sent != null && now - sent.sentAt < pageDurationMs(sent.text) &&
                message.pages.singleOrNull() == sent.text) return false
            awaitRecentSpeechUpdate(now)
            return true
        }
    }

    private data class ProvisionalPage(val text: String, val sentAt: Long)
    @Volatile private var lastSpeechUpdate = -MANUAL_LIVE_INTERVAL_MS
    private suspend fun awaitRecentSpeechUpdate(now: Long = SystemClock.elapsedRealtime()) {
        val wait = MANUAL_LIVE_INTERVAL_MS - (now - lastSpeechUpdate)
        if (wait > 0) delay(wait)
    }

    fun speechPublication(active: () -> Boolean, update: (String, String) -> Unit): LiveSpeech = SpeechPublication(active, update)

    private fun clearLiveUpdate() {
        pendingLive = false
        manual.update(null)
    }

    private fun refreshLive() {
        pendingLive = false
        if (!live || composing || input.telemetry || problem.isNotEmpty() || osc.target.endpoint == null) {
            manual.update(null)
        } else if (busyManual) pendingLive = true
        else manual.update(draft())
    }

    fun setLive(enabled: Boolean) {
        setLive(enabled, null)
    }

    private fun setLive(enabled: Boolean, ticket: String?) {
        if (enabled == live) return
        if (enabled && (!automaticChatAvailable || dictationActive() || locked || inferenceReserved() || input.telemetry || osc.target.endpoint == null || !allowed() ||
                translate && !translationReady || composing)) return
        liveEnabled = enabled
        liveWeb = enabled && ticket != null
        if (!enabled && webLiveTicket != null) {
            webLiveEpoch++
            webLiveTicket = null
            webLiveTimeout?.cancel()
            webLiveTimeout = null
            webLiveUntil = 0L
        }
        revision++
        if (liveWeb) {
            webLiveTicket = ticket
            keepWebLive(ticket)
            clearLiveUpdate()
        } else refreshLive()
    }

    fun ownsWebLive(ticket: String?) = ticket != null && webLiveTicket == ticket

    fun expireWebLive() {
        if (liveWeb && SystemClock.elapsedRealtime() >= webLiveUntil) setLive(false)
    }

    fun keepWebLive(ticket: String?) {
        if (!ownsWebLive(ticket)) return
        webLiveTimeout?.cancel()
        webLiveUntil = SystemClock.elapsedRealtime() + WEB_LIVE_TIMEOUT
        webLiveTimeout = scope.launch {
            delay(WEB_LIVE_TIMEOUT)
            setLive(false)
        }
    }

    fun mayStartWebLive(ticket: String, epoch: Long) =
        ownsWebLive(ticket) || !live && epoch == webLiveEpoch

    fun startWebLive(ticket: String) {
        if (ownsWebLive(ticket)) keepWebLive(ticket) else setLive(true, ticket)
    }

    fun stopWebLive(ticket: String, epoch: Long) {
        if (ownsWebLive(ticket)) setLive(false)
        else if (!live && epoch == webLiveEpoch) {
            // A keepalive revoke can overtake its own initial enable. Invalidate that epoch
            // while idle so a late consent cannot resume automatic publication.
            webLiveEpoch++
        }
    }

    fun enableSplit(enabled: Boolean) {
        if (locked || enabled == split) return
        split = enabled
        prefs.edit { putBoolean("splitManual", split) }
        revision++
        if (liveWeb) clearLiveUpdate() else if (live) refreshLive()
    }

    fun configureSplit(seconds: Int, cycles: Int): Boolean {
        if (locked || composing || dictationActive() || seconds !in splitIntervals || cycles !in splitCycleRange) return false
        if (seconds == splitSeconds && cycles == splitCycles) return true
        splitSeconds = seconds
        splitCycles = cycles
        revision++
        prefs.edit { putInt("splitSeconds", seconds); putInt("splitCycles", cycles) }
        // Changing the pace is not a public keystroke.
        if (live) clearLiveUpdate()
        return true
    }

    fun enableTranslation(enabled: Boolean) {
        if (locked || enabled == translate || enabled && !translationReady) return
        // Turning off translation must never start publishing someone's original words.
        if (live && !enabled) setLive(false)
        translate = enabled
        revision++
        if (liveWeb) clearLiveUpdate() else if (live) refreshLive()
    }

    fun configureTranslation(language: String, original: Boolean) {
        if (locked || language !in mtLanguages) return
        if (live) setLive(false)
        translationLanguage = language
        showOriginal = original
        revision++
        prefs.edit { putString("manualLanguage", language); putBoolean("manualOriginal", original) }
    }

    fun send(mode: Delivery): Boolean {
        if (dictationActive()) return false
        if (!input.telemetry) {
            if (composing || mode != Delivery.POST && !singlePageOptions) return false
            if (mode == Delivery.POST && (translate || split || live)) return postManual()
        }
        return send(input, mode, consumeDraft = true)
    }

    private fun postManual(): Boolean {
        if (blocksInput || inferenceReserved() || problem.isNotEmpty() || osc.target.endpoint == null || !allowed()) return false
        return postPrepared(draft(), draftRevision)
    }

    /** Posts just the utterance. An existing editor draft never becomes part of an automatic post. */
    fun postSpeech(snapshot: ManualDraft, text: String, speech: LiveSpeech?, onFailure: () -> Boolean): Boolean {
        speech?.close()
        if (!maySendSpeech(snapshot) || editProblem(text).isNotEmpty() || text.isBlank() ||
            snapshot.language == null && !snapshot.split && textProblem(text).isNotEmpty()) return false
        return postPrepared(snapshot.copy(text = text), null, speech, onFailure)
    }

    private fun restorableDraft() = playingDraft?.takeIf {
        it.edit == draftRevision && input.plain.isEmpty() && !input.telemetry && !composing
    }

    private fun restorePlayingDraft() {
        val pending = restorableDraft()
        playingDraft = null
        if (pending == null) return
        input = input.copy(plain = pending.text)
        revision++
        draftRevision++
    }

    private fun postPrepared(
        frozen: ManualDraft, frozenDraftRevision: Long?, speech: LiveSpeech? = null,
        onFailure: (() -> Boolean)? = null,
    ): Boolean {
        if (interruptible) cancelSend(restore = frozenDraftRevision != null)
        busyManual = true
        sending = true
        manualPriority(0)
        pendingLive = false
        output = if (frozen.language != null) "正在本机翻译…" else "正在发送…"
        var at = 0
        var total = 0
        var round = 0
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = manual.post(frozen, {
                    when {
                        speech != null -> speech.needsFinal(it, frozen.sound)
                        frozenDraftRevision == null -> { awaitRecentSpeechUpdate(); true }
                        else -> true
                    }
                }, speech = speech?.preview, onFirstPageSent = {
                    if (draftRevision == frozenDraftRevision && !composing) {
                        input = input.copy(plain = "")
                        revision++
                        draftRevision++
                        playingDraft = PlayingDraft(frozen.text, revision, draftRevision)
                    }
                    pageTicket = System.nanoTime().toString()
                }) { index, count ->
                    if (index == 0) round++
                    at = index + 1
                    total = count
                    output = if (count > 1 && frozen.splitCycles > 1) {
                        "正在发送第 $round/${frozen.splitCycles} 轮 · 第 $at/$count 页…"
                    } else "正在发送第 $at/$count 页…"
                }
                ensureActive()
                playingDraft = null
                history = (history + SentMessage(System.nanoTime(), result.text)).takeLast(100)
                if (draftRevision == frozenDraftRevision && !composing) {
                    input = input.copy(plain = "")
                    revision++
                    draftRevision++
                }
                output = when {
                    total == 0 -> "已显示本次语音，请在游戏里查看。"
                    total > 1 -> "已发出全部 $total 页。"
                    else -> "已发送一次，请在游戏里查看。"
                }
            } catch (e: CancellationException) { throw e }
            catch (e: ManualProblem) {
                if (job !== coroutineContext.job) return@launch
                output = e.reason + if (onFailure?.invoke() == true) " 已保留语音草稿。" else ""
            }
            catch (_: Exception) {
                if (job !== coroutineContext.job) return@launch
                val saved = if (onFailure?.invoke() == true) " 已保留语音草稿。" else ""
                output = (if (at == 0) "离线翻译或排版失败，未发送。" else "第 $at/$total 页发送失败，已停止，不会自动重发。") + saved
            } finally {
                if (job === coroutineContext.job) {
                    restorePlayingDraft()
                    job = null
                    sending = false
                    pageTicket = ""
                    busyManual = false
                    if (pendingLive) refreshLive()
                    changed()
                }
            }
        }
        job?.start()
        return true
    }

    fun sendPhrase(phrase: String): Boolean {
        if (dictationActive()) return false
        return send(input.copy(telemetry = false, plain = phrase), Delivery.POST, consumeDraft = false)
    }

    private fun send(source: ChatText, mode: Delivery, consumeDraft: Boolean): Boolean {
        if (mode == Delivery.REPEAT && !automaticChatAvailable) return false
        if (locked && (!interruptible || source.telemetry || mode != Delivery.POST)) return false
        if (!allowed() || (if (consumeDraft) problemFor(source) else textProblem(source.plain)).isNotEmpty()) return false
        val address = osc.target.endpoint ?: return false
        cancelPages()
        manual.update(null)
        output = ""
        sendingTelemetry = source.telemetry
        publishing = mode == Delivery.REPEAT
        sending = true
        manualPriority(0)
        changed()
        if (!sending) return false
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                do {
                    val text = if (source.telemetry && !monitor.fresh) null
                        else processor.process(source.render(monitor.reading))
                    ensureActive()
                    if (text == null || source.telemetry && !monitor.fresh) {
                        sending = false
                        output = "采样中断，已暂停发送。"
                    } else {
                        sending = true
                        val error = textProblem(text)
                        if (error.isNotEmpty()) {
                            output = error
                            break
                        }
                        sendManualPage(address, text, source.sound, publish = mode != Delivery.DRAFT)
                        if (mode == Delivery.POST && !source.telemetry) {
                            history = (history + SentMessage(System.nanoTime(), text)).takeLast(100)
                        }
                        // Only a completed one-off manual post consumes the draft. Invalidate
                        // stale browser edits just as for a clear performed on the phone.
                        if (consumeDraft && mode == Delivery.POST && !source.telemetry && input == source) {
                            input = source.copy(plain = "")
                            revision++
                            draftRevision++
                        }
                        sending = false
                        output = when (mode) {
                            Delivery.REPEAT -> "每 ${source.seconds} 秒广播 · 后台继续发送"
                            Delivery.POST -> "已发送一次，请在游戏里查看。"
                            Delivery.DRAFT -> "已发出填入请求，请在游戏里确认。"
                        }
                    }
                    if (publishing) delay(source.seconds * 1000L)
                } while (publishing && isActive)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (job === coroutineContext.job) output = "文字处理或发送失败，请检查网络和 OSC 目标。"
            } finally {
                if (job === coroutineContext.job) {
                    sending = false
                    publishing = false
                    sendingTelemetry = false
                    job = null
                    changed()
                }
            }
        }
        job?.start()
        return true
    }

    fun telemetryDisconnected() {
        if (!sendingTelemetry || !locked) return
        val repeating = publishing
        stop()
        output = if (repeating) "头显连接中断，监控广播已停止。恢复连接后请手动开启。"
            else "头显连接中断，请重新确认发送结果。"
    }

    private fun recordReadingTime(reading: Long, manualMessage: Boolean = true) {
        chatReadableUntil = SystemClock.elapsedRealtime() + reading
        if (manualMessage) manualPriority(reading)
    }

    /** Share the wire and the last message's reading window with manual text and broadcasts. */
    suspend fun awaitChatReadingWindow() {
        while (true) {
            val wait = chatReadableUntil - SystemClock.elapsedRealtime()
            if (wait <= 0) return
            delay(wait)
        }
    }

    suspend fun sendVoice(address: InetSocketAddress, text: String, bind: (DatagramSocket) -> Unit,
                          sendIfCurrent: (() -> Unit) -> Boolean): Boolean = wire.withLock {
        if (locked || live || !voiceActive() || !allowed() || address != osc.target.endpoint ||
            SystemClock.elapsedRealtime() < chatReadableUntil) return@withLock false
        val sent = withContext(Dispatchers.IO) {
            Chatbox.send(address, text, true, false, bind) { send ->
                ensureActive()
                sendIfCurrent {
                    ensureActive()
                    check(allowed())
                    send()
                }
            }
        }
        if (sent) recordReadingTime(pageDurationMs(text), manualMessage = false)
        sent
    }

    fun cancelPages() {
        if (interruptible) cancelSend()
    }

    fun stop() {
        setLive(false)
        cancelSend()
    }

    private fun cancelSend(restore: Boolean = true) {
        pendingLive = false
        manual.update(null)
        // Detach first so a cancellation handler cannot clear a newer draft, status or job.
        val previous = job
        job = null
        synchronized(packetGate) { previous?.cancel() }
        if (restore) restorePlayingDraft() else playingDraft = null
        pageTicket = ""
        busyManual = false
        sending = false
        publishing = false
        sendingTelemetry = false
        output = ""
        changed()
    }

    private companion object { const val WEB_LIVE_TIMEOUT = 4_500L }
}
