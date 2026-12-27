package io.pocketosc.translation

import io.pocketosc.chat.textProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
    private val capturedAt: () -> Long = now,
    private val onDropped: (Long) -> Unit = {},
) {
    private data class CaptionKey(val generation: Long, val block: Long)
    private class Caption(val key: CaptionKey, val pages: List<String>, var expiresAt: Long) {
        var next = 0
        var refused = false
    }
    private var stopped = false
    private var pending: Caption? = null
    @Volatile private var latest: Caption? = null
    private var drain: Job? = null
    private var nextSend = 0L
    private var lastSent: Pair<CaptionKey, String>? = null

    fun offer(generation: Long, block: Long, pages: List<String>) {
        if (stopped) return
        val nowMs = now()
        // The first page's budget includes waiting for recognition, translation and the wire.
        val expiresAt = minOf(capturedAt(), nowMs) + MAX_AGE_MS
        if (nowMs >= expiresAt || pages.isEmpty() || pages.size > MAX_PAGES || pages.any { textProblem(it).isNotEmpty() }) {
            invalidate(generation)
            onDropped(generation)
            return
        }
        val key = CaptionKey(generation, block)
        val previous = latest
        // Keep a partially sent page group only when this update belongs to the same block.
        if (previous?.key == key && previous.pages == pages) return
        val caption = Caption(key, pages.toList(), expiresAt)
        pending = caption
        latest = caption
        if (drain?.isActive == true) return
        drain = scope.launch(start = CoroutineStart.LAZY) {
            while (pending != null) {
                val wait = nextSend - now()
                if (wait > 0) delay(wait)
                awaitWire()
                ensureActive()
                val caption = pending ?: break
                if (now() >= caption.expiresAt) {
                    drop(caption)
                    continue
                }
                val page = caption.pages[caption.next]
                val deadline = caption.expiresAt
                val duplicate = lastSent == (caption.key to page)
                val sent = try {
                    !duplicate && emit(caption.key.generation, page) { latest === caption && now() < deadline }
                }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (latest !== caption) continue
                    drop(caption)
                    if (now() < deadline) onFailure()
                    continue
                }
                ensureActive()
                // An update can arrive after the socket write but before the IO dispatcher
                // returns. Account for that actual send without advancing the newer group.
                if (sent && latest?.key?.generation == caption.key.generation) {
                    lastSent = caption.key to page
                    val sentAt = now()
                    val readFor = interval(page)
                    nextSend = maxOf(nextSend, sentAt + readFor)
                    caption.expiresAt = maxOf(caption.expiresAt, sentAt + readFor + MAX_AGE_MS)
                    onSent(page)
                }
                if (latest !== caption) continue
                if (!sent && !duplicate) {
                    // Retry only an explicit non-send. Never skip to page 2 after a refusal.
                    if (!caption.refused && now() + RETRY_MS < deadline) {
                        caption.refused = true
                        delay(RETRY_MS)
                        continue
                    }
                    drop(caption)
                    continue
                }
                caption.refused = false
                if (++caption.next == caption.pages.size) pending = null
            }
        }
        drain?.start()
    }

    private fun drop(caption: Caption) {
        if (latest !== caption) return
        pending = null
        latest = null
        onDropped(caption.key.generation)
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
        stopped = true
        yieldToManual()
    }

    companion object {
        const val MAX_AGE_MS = 12_000L
        private const val RETRY_MS = 180L
        const val MAX_PAGES = 4
    }
}
