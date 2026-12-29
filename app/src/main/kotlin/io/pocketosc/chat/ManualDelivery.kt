package io.pocketosc.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.extensions.ExtensionUnavailableException
import io.pocketosc.online.OnlineException
import io.pocketosc.online.notice
import io.pocketosc.online.temporary
import io.pocketosc.translation.*
import io.pocketosc.sharing.SharedModelFailure
import io.pocketosc.sharing.SHARED_FAILED
import java.net.InetSocketAddress
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** The path controls debounce and whether a final send may claim a request in flight. */
internal enum class TranslationPath(val progress: String, val unavailable: String) {
    LOCAL("正在本机翻译…", "离线翻译不可用，请检查模型。"),
    CLOUD(ONLINE_TRANSLATING, "在线翻译或排版失败，未发送。"),
    LAN("局域网翻译中…", SHARED_FAILED),
    EXTENSION(EXTENSION_TRANSLATING, EXTENSION_FAILED),
}

internal val splitIntervals = listOf(3, 5, 7, 10, 15)
internal val splitCycleRange = 1..5

/** Everything able to affect the packet is frozen before inference starts. */
internal data class ManualDraft(
    val revision: Long, val address: InetSocketAddress, val text: String, val sound: Boolean,
    val split: Boolean, val language: String?, val original: Boolean,
    val splitSeconds: Int = 5, val splitCycles: Int = 1,
) {
    init { require(splitSeconds in splitIntervals && splitCycles in splitCycleRange) }
}

internal class ManualProblem(val reason: String) : Exception()

internal data class PlannedMessage(val text: String, val pages: List<String>)

internal suspend fun planManual(draft: ManualDraft, translator: Translator?): PlannedMessage {
    val source = TranslationLine("und", draft.text)
    val translation = draft.language?.let { language ->
        val result = try { checkNotNull(translator).translate(source, language).trim() }
        catch (_: SharedModelFailure) { throw ManualProblem(SHARED_FAILED) }
        catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw ManualProblem("未得到有效译文，没有发送。")
        }
        if (result.isBlank()) throw ManualProblem("未得到有效译文，没有发送。")
        TranslationLine(language, result)
    }
    currentCoroutineContext().ensureActive()
    return withContext(Dispatchers.Default) {
        val pages = try {
            PagePlanner.manual(draft.text, translation, showOriginal = draft.original)
        } catch (_: IllegalArgumentException) {
            throw ManualProblem("文字含无效字符或单个字素太长，无法安全拆分。")
        }
        if (pages.isEmpty()) throw ManualProblem("没有可发送的内容。")
        if (!draft.split && pages.size > 1) throw ManualProblem("内容超过 144 单元或 9 行，请开启智能拆分。")
        val text = when {
            translation == null -> draft.text
            draft.original -> draft.text + "\n" + translation.text
            else -> translation.text
        }
        PlannedMessage(text, pages.map { it.text })
    }
}

/**
 * A single press owns this cache. Live speech follows the latest page even with splitting off.
 * A clipped preview cannot be mistaken for a complete message on release.
 */
internal class SpeechPreview(private val translator: Translator?) {
    private var prepared: Pair<ManualDraft, PlannedMessage>? = null

    suspend fun render(draft: ManualDraft): Pair<String, Boolean> {
        prepared = null
        val source = recentSpeech(draft.text)
        if (source.isBlank()) throw ManualProblem("没有可发送的内容。")
        val message = planManual(draft.copy(text = source, split = true), translator)
        val clipped = source != draft.text || message.pages.size > 1
        if (source == draft.text) prepared = draft to message
        return message.pages.last() to clipped
    }

    fun take(draft: ManualDraft): PlannedMessage? {
        val result = prepared
        prepared = null
        val message = result?.takeIf { it.first == draft }?.second ?: return null
        // The translation already exists. Enforcing split here avoids a second, billable request.
        if (!draft.split && message.pages.size > 1) throw ManualProblem("内容超过 144 单元或 9 行，请开启智能拆分。")
        return message
    }
}

/**
 * One press owns its live worker. Releasing the button stops OSC updates immediately. An
 * automatic post can claim a cloud translation already in progress, including its failure.
 * Cancelling the gesture, by contrast, stops all work that no post has claimed.
 */
internal abstract class LiveSpeech(
    scope: CoroutineScope,
    translator: Translator?,
    private val path: TranslationPath,
    private val active: () -> Boolean,
    private val maySend: (ManualDraft) -> Boolean,
    private val update: (String, String) -> Unit,
) : AutoCloseable {
    private val preview = SpeechPreview(translator)
    private val queue = Channel<ManualDraft>(Channel.CONFLATED)
    private var pending: Job? = null
    private var missed: Pair<ManualDraft, String>? = null
    private var claimed = false
    private val sendGate = Any()
    @Volatile private var released = false

    var failure by mutableStateOf<String?>(null)
        private set

    protected abstract suspend fun publish(draft: ManualDraft, page: String)
    abstract suspend fun needsFinal(message: PlannedMessage, sound: Boolean): Boolean

    protected fun current(draft: ManualDraft) = !released && active() && maySend(draft)

    protected fun sendIfCurrent(draft: ManualDraft, send: () -> Unit): Boolean = synchronized(sendGate) {
        if (!current(draft)) false else { send(); true }
    }

    private fun failed(error: Exception) {
        if (failure != null) return
        failure = when (error) {
            is ExtensionUnavailableException -> EXTENSION_FAILED
            is OnlineException -> error.notice()
            is ManualProblem -> error.reason
            else -> "实时翻译或发送失败。"
        }
        // Terminal errors and failed sends cannot be retried by new words or by releasing.
        close()
    }

    private val worker = scope.launch {
        for (draft in queue) {
            if (!current(draft) || missed?.first == draft) continue
            missed = null
            try {
                if (path != TranslationPath.LOCAL && draft.language != null) update("", path.progress)
                val (page, rolled) = preview.render(draft)
                ensureActive()
                if (!current(draft)) continue
                pending?.cancel()
                update(page, if (rolled) "实时只更新末页 · 其他玩家可见" else "实时显示中 · 其他玩家可见")
                pending = launch {
                    try { publish(draft, page) }
                    catch (error: Exception) { ensureActive(); failed(error) }
                }
            } catch (error: Exception) {
                ensureActive()
                if (error is OnlineException && error.temporary && current(draft)) {
                    // A later settled transcript may recover. Release must never replay this draft.
                    pending?.cancel()
                    missed = draft to error.notice()
                    update("", error.notice())
                } else failed(error)
            }
        }
    }

    fun offer(draft: ManualDraft) {
        if (released) return
        if (draft.language == null) pending?.cancel()
        queue.trySend(draft)
    }

    fun release() {
        synchronized(sendGate) {
            if (released) return
            released = true
        }
        queue.close()
        pending?.cancel()
        if (failure == null) failure = missed?.second
        missed = null
        if (path == TranslationPath.LOCAL) worker.cancel()
        update("", failure.orEmpty())
    }

    override fun close() {
        release()
        if (!claimed) worker.cancel()
    }

    fun claim(): Boolean {
        release()
        if (claimed || failure != null) return false
        claimed = true
        return true
    }

    suspend fun take(draft: ManualDraft): PlannedMessage? {
        check(claimed)
        try {
            worker.join()
            failure?.let { throw ManualProblem(it) }
            return preview.take(draft)
        } finally { worker.cancel() }
    }
}

/** Main dispatcher only. A live preview can be superseded, but the final send independently
 * owns the exact inference it claimed. Preparing new input never cancels that inference. */
internal class ManualDelivery(
    private val scope: CoroutineScope,
    private val prepare: suspend (ManualDraft) -> PlannedMessage,
    private val emit: suspend (ManualDraft, String, Boolean, Long) -> Unit,
    private val preview: (String, String) -> Unit,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val mayPublishLive: () -> Boolean = { true },
    private val path: () -> TranslationPath = { TranslationPath.LOCAL },
    private val stopLive: () -> Unit = {},
) {
    private data class Candidate(val draft: ManualDraft, val result: Deferred<PlannedMessage>)
    private var candidate: Candidate? = null
    private var refresh: Job? = null
    private var nextUpdate = 0L
    private var lastLive: Pair<InetSocketAddress, String>? = null

    fun cancelLive() {
        refresh?.cancel()
        refresh = null
        candidate?.result?.cancel()
        candidate = null
        preview("", "")
    }

    fun update(draft: ManualDraft?) {
        cancelLive()
        if (draft == null) {
            lastLive = null
            return
        }
        refresh = scope.launch {
            val selected = path()
            pause(if (draft.language == null) 300L else if (selected != TranslationPath.LOCAL) 1_200L else 500L)
            ensureActive()
            if (draft.language != null) preview("", selected.progress)
            val task = scope.async(start = CoroutineStart.LAZY) { prepare(draft) }
            candidate = Candidate(draft, task)
            try {
                val message = task.await()
                ensureActive()
                // Show only the current tail while editing. The final send covers the full group.
                val page = message.pages.last()
                preview(page, if (message.pages.size > 1) "实时仅更新末页，发送时依次发出全部 ${message.pages.size} 页。" else "实时显示中 · 其他玩家可见")
                if (lastLive == (draft.address to page)) return@launch
                val wait = nextUpdate - now()
                if (wait > 0) pause(wait)
                ensureActive()
                if (!mayPublishLive()) return@launch
                emit(draft, page, false, pageDurationMs(page))
                nextUpdate = now() + MANUAL_LIVE_INTERVAL_MS
                lastLive = draft.address to page
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (candidate?.result === task) {
                    candidate = null
                    if (e is ExtensionUnavailableException) {
                        stopLive()
                        preview("", EXTENSION_FAILED)
                    } else if (e is OnlineException) {
                        if (!e.temporary) stopLive()
                        preview("", e.notice())
                    } else preview("", (e as? ManualProblem)?.reason ?: "实时翻译或发送失败，未改发原文。")
                }
            }
        }
    }

    /** Called before the first suspension in a confirmed send. */
    suspend fun post(
        draft: ManualDraft,
        beforeFirstPage: suspend (PlannedMessage) -> Boolean = { true },
        speech: LiveSpeech? = null,
        onFirstPageSent: () -> Unit = {},
        progress: (Int, Int) -> Unit,
    ): PlannedMessage {
        val reused = candidate?.takeIf { speech == null && it.draft == draft }?.result
        if (reused != null) candidate = null
        cancelLive()
        lastLive = null
        val message = try { speech?.take(draft) ?: reused?.await() ?: prepare(draft) } finally { reused?.cancel() }
        if (!beforeFirstPage(message)) return message
        val pages = message.pages.toList()
        val multiPage = pages.size > 1
        val cycles = if (multiPage) draft.splitCycles else 1
        repeat(cycles) { cycle ->
            for ((index, page) in pages.withIndex()) {
                currentCoroutineContext().ensureActive()
                progress(index, pages.size)
                val duration = if (multiPage) draft.splitSeconds * 1_000L else pageDurationMs(page)
                emit(draft, page, draft.sound && index == 0, duration)
                currentCoroutineContext().ensureActive()
                nextUpdate = now() + duration
                if (multiPage && cycle == 0 && index == 0) onFirstPageSent()
                if (index < pages.lastIndex || cycle < cycles - 1) pause(duration)
            }
        }
        return message
    }
}

internal const val MANUAL_LIVE_INTERVAL_MS = 1_500L
