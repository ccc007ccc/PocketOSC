package io.pocketosc.chat

import io.pocketosc.translation.*
import java.net.InetSocketAddress
import kotlinx.coroutines.*

/** Everything able to affect the packet is frozen before inference starts. */
internal data class ManualDraft(
    val revision: Long, val address: InetSocketAddress, val text: String, val sound: Boolean,
    val split: Boolean, val language: String?, val original: Boolean,
)

internal class ManualProblem(val reason: String) : Exception()

internal data class PlannedMessage(val text: String, val pages: List<String>)

internal suspend fun planManual(draft: ManualDraft, translator: Translator?): PlannedMessage {
    val source = TranslationLine("und", draft.text)
    val translation = draft.language?.let { language ->
        val result = checkNotNull(translator).translate(source, language).trim()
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
        if (source == draft.text && (draft.split || message.pages.size == 1)) prepared = draft to message
        return message.pages.last() to clipped
    }

    fun take(draft: ManualDraft): PlannedMessage? {
        val result = prepared
        prepared = null
        return result?.takeIf { it.first == draft }?.second
    }
}

/** Main dispatcher only. A live preview can be superseded, but the final send independently
 * owns the exact inference it claimed. Preparing new input never cancels that inference. */
internal class ManualDelivery(
    private val scope: CoroutineScope,
    private val prepare: suspend (ManualDraft) -> PlannedMessage,
    private val emit: suspend (ManualDraft, String, Boolean) -> Unit,
    private val preview: (String, String) -> Unit,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val mayPublishLive: () -> Boolean = { true },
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
            pause(if (draft.language == null) 300L else 500L)
            ensureActive()
            if (draft.language != null) preview("", "正在本机翻译…")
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
                emit(draft, page, false)
                nextUpdate = now() + MANUAL_LIVE_INTERVAL_MS
                lastLive = draft.address to page
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (candidate?.result === task) {
                    candidate = null
                    preview("", (e as? ManualProblem)?.reason ?: "实时翻译或发送失败，未改发原文。")
                }
            }
        }
    }

    /** Called before the first suspension in a confirmed send. */
    suspend fun post(
        draft: ManualDraft,
        beforeFirstPage: suspend (PlannedMessage) -> Boolean = { true },
        speech: SpeechPreview? = null,
        progress: (Int, Int) -> Unit,
    ): PlannedMessage {
        val reused = candidate?.takeIf { speech == null && it.draft == draft }?.result
        if (reused != null) candidate = null
        cancelLive()
        lastLive = null
        val message = try { speech?.take(draft) ?: reused?.await() ?: prepare(draft) } finally { reused?.cancel() }
        if (!beforeFirstPage(message)) return message
        for ((index, page) in message.pages.withIndex()) {
            currentCoroutineContext().ensureActive()
            progress(index, message.pages.size)
            emit(draft, page, draft.sound && index == 0)
            nextUpdate = now() + pageDurationMs(page)
            if (index < message.pages.lastIndex) pause(pageDurationMs(page))
        }
        return message
    }
}

internal const val MANUAL_LIVE_INTERVAL_MS = 1_500L
