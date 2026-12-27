package io.pocketfbt

import io.pocketfbt.translation.pageDurationMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Main dispatcher only. Keep the newest caption and a bounded number of its continuation pages. */
internal class VoiceCaptionDelivery(
    private val scope: CoroutineScope,
    private val emit: suspend (Long, String, () -> Boolean) -> Boolean,
    private val onSent: (String) -> Unit,
    private val onFailure: () -> Unit,
    private val awaitWire: suspend () -> Unit = {},
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val interval: (String) -> Long = ::pageDurationMs,
) {
    private data class CaptionKey(val generation: Long, val block: Long)
    private data class Caption(val key: CaptionKey, val pages: List<String>, var expiresAt: Long, var next: Int = 0)
    private var pending: Caption? = null
    @Volatile private var latest: Caption? = null
    private var drain: Job? = null
    private var nextSend = 0L
    private var lastSent: Pair<CaptionKey, String>? = null

    fun offer(generation: Long, block: Long, pages: List<String>) {
        if (pages.isEmpty() || pages.size > MAX_PAGES || pages.any { textProblem(it).isNotEmpty() }) return
        val key = CaptionKey(generation, block)
        val previous = latest
        // Keep a partially sent page group only when this update belongs to the same block.
        if (previous?.key == key && previous.pages == pages) return
        val caption = Caption(key, pages.toList(), now() + MAX_AGE_MS)
        pending = caption
        latest = caption
        if (drain?.isActive == true) return
        drain = scope.launch {
            while (true) {
                val wait = nextSend - now()
                if (wait > 0) delay(wait)
                awaitWire()
                ensureActive()
                val caption = pending ?: break
                if (now() >= caption.expiresAt) {
                    pending = null
                    latest = null
                    break
                }
                val page = caption.pages[caption.next++]
                if (caption.next == caption.pages.size) pending = null
                if (lastSent == (caption.key to page)) continue
                val sent = try { emit(caption.key.generation, page) { latest === caption } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    pending = null
                    latest = null
                    onFailure()
                    break
                }
                if (sent) {
                    lastSent = caption.key to page
                    val sentAt = now()
                    val readFor = interval(page)
                    nextSend = maxOf(nextSend, sentAt + readFor)
                    // Once started, a group can spend longer on its own reading windows.
                    // A newer caption can still replace it at any time.
                    caption.expiresAt = maxOf(caption.expiresAt, sentAt + readFor + MAX_AGE_MS)
                    onSent(page)
                } else if (latest === caption && pending == null) {
                    latest = null
                }
            }
        }
    }

    fun invalidate(generation: Long) {
        if (pending?.key?.generation == generation) pending = null
        if (latest?.key?.generation == generation) latest = null
        if (lastSent?.first?.generation == generation) lastSent = null
    }

    /** Explicit messages get the reading window and no stale voice updates resume after them. */
    fun yieldToManual(holdMs: Long = 0) {
        pending = null
        latest = null
        lastSent = null
        nextSend = maxOf(nextSend, now() + holdMs)
        drain?.cancel()
        drain = null
    }

    fun stop() {
        yieldToManual()
    }

    companion object {
        private const val MAX_AGE_MS = 12_000L
        const val MAX_PAGES = 4
    }
}
