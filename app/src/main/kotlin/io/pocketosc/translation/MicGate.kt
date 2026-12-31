package io.pocketosc.translation

/** Each read transfers an owned 20ms mono PCM16 frame to the caller. Null means capture was lost. */
internal fun interface AudioSource {
    /** Remote capture must acknowledge a new OPEN interval before producing eligible audio. */
    val requiresOpenWindow: Boolean get() = false
    /** The last frame was silenced by Android's capture policy. The recorder is still alive. */
    val inputSilenced: Boolean get() = false
    fun open() {}
    fun read(): ShortArray?
    /** A finite input may end normally after its user explicitly finishes dictation. */
    fun endOfInput(): Boolean = false
    fun close() {}
    /** Called on the capture worker before its first read after an interruption. */
    fun discardBufferedAudio(earliestMs: Long) {}
    fun captureTime(readStartedMs: Long): CaptureTime? = CaptureTime(readStartedMs, readStartedMs + Segmenter.FRAME_MS)
}

internal enum class GameMic { OFF, WAITING, OPEN, MUTED }

internal data class CaptureTime(val startMs: Long, val endMs: Long, val window: Long? = null)

/**
 * Serializes stop, manual chat priority and the final socket write. The capture worker owns
 * open/close and reads outside this lock so a slow device cannot block the stop button.
 */
internal class MicGate(
    private val source: AudioSource,
    private val nowMs: () -> Long,
    private val vad: (ShortArray) -> Vad,
    private val onSegment: (AudioSegment) -> Unit,
    private val onSilence: (Long) -> Unit,
    private val onCancel: (Long) -> Unit,
    private val onStream: ((SpeechStream) -> Unit)? = null,
    private val preferPauses: Boolean = false,
) {
    private var generation = 0L
    // An OPEN interval changes on every unmute. The recognition generation survives a
    // normal mute so the confirmed last phrase may finish and be posted afterwards.
    private var window = 0L
    private var segmenter: Segmenter? = null
    private var earliestMs = 0L
    private var boundary = false
    private var pendingBoundary: Long? = null

    private class PendingFrame(val time: CaptureTime, val pcm: ShortArray)
    private val pending = ArrayDeque<PendingFrame>()
    private var confirmedMs = 0L
    @Volatile var gameMic = GameMic.OFF
        private set
    @Volatile var inputSilenced = false
        private set

    @Synchronized fun start(followGameMic: Boolean = false) {
        check(segmenter == null)
        check(!source.requiresOpenWindow || followGameMic)
        gameMic = if (followGameMic) GameMic.WAITING else GameMic.OFF
        generation++
        earliestMs = nowMs()
        if (generation > 1) pendingBoundary = earliestMs
        segmenter = Segmenter(generation, generation, streaming = true,
            onSilence = { boundary = true }, onStream = onStream, preferPauses = preferPauses, vad = vad)
    }

    /** Drop all unfinished audio, including a pending read and frames buffered by the device. */
    @Synchronized fun reset(): Long? {
        if (segmenter == null) return null
        cancelGeneration()
        start(gameMic != GameMic.OFF)
        return generation
    }

    @Synchronized fun stop() {
        cancelGeneration()
        inputSilenced = false
    }

    private fun cancelGeneration() {
        val active = segmenter ?: return
        segmenter = null
        boundary = false
        discardPending()
        active.clear()
        onCancel(generation)
    }

    private fun discardPending() {
        while (pending.isNotEmpty()) pending.removeFirst().pcm.fill(0)
    }

    /** Only audio bracketed by fresh OPEN readings may enter VAD, ASR or cloud requests. */
    @Synchronized fun observe(muted: Boolean?, requestedMs: Long) {
        val active = segmenter ?: return
        if (inputSilenced || gameMic == GameMic.OFF || requestedMs < earliestMs) return
        val now = nowMs()
        if (muted == null || now - requestedMs !in 0..MAX_GAP_MS || stale(now)) {
            if (gameMic != GameMic.WAITING) reset()
            return
        }
        confirmedMs = requestedMs
        if (muted) {
            val wasOpen = gameMic == GameMic.OPEN
            gameMic = GameMic.MUTED
            if (wasOpen) {
                // Only a normal mute finishes the confirmed tail. Keep existing work alive
                // but never carry pre-roll, overlap or sentence context across a mute.
                discardPending()
                val tail = active.finish()
                active.clear()
                if (tail != null) onSegment(tail)
                if (segmenter === active) onSilence(generation)
            }
        } else if (gameMic != GameMic.OPEN) {
            window++
            gameMic = GameMic.OPEN
            earliestMs = now
            pendingBoundary = now
        } else {
            while (pending.isNotEmpty() && pending.first().time.endMs <= confirmedMs) {
                val frame = pending.removeFirst()
                try { push(frame.pcm, frame.time) } finally { frame.pcm.fill(0) }
            }
        }
    }

    private fun stale(now: Long) = (gameMic == GameMic.OPEN || gameMic == GameMic.MUTED) &&
        now - confirmedMs > MAX_GAP_MS

    @Synchronized fun expire() {
        if (stale(nowMs())) reset()
    }

    private fun push(pcm: ShortArray, time: CaptureTime) {
        val expected = generation
        val segment = checkNotNull(segmenter).push(pcm, time.startMs)
        if (boundary) {
            boundary = false
            onSilence(expected)
        }
        if (segment != null) {
            if (current(expected)) onSegment(segment) else segment.pcm.fill(0)
        }
    }

    @Synchronized fun current(expected: Long) = segmenter != null && generation == expected

    /** Returned only to the capturing tab. Zero requests silence until the next OPEN. */
    @Synchronized fun openWindow(): Long =
        if (segmenter != null && gameMic == GameMic.OPEN && !stale(nowMs())) window else 0L

    // The IO send may beat the next main-thread watchdog tick after a stalled status request.
    @Synchronized fun deliver(expected: Long, send: () -> Boolean) =
        current(expected) && !inputSilenced && (gameMic == GameMic.OFF || !stale(nowMs())) && send()

    /** False ends capture on a lost input. Frames owned by an earlier generation are discarded. */
    fun read(): Boolean {
        val discardBefore: Long?
        val expected = synchronized(this) {
            if (segmenter == null) return false
            discardBefore = pendingBoundary
            pendingBoundary = null
            generation
        }
        // A reset during either operation below invalidates this entire read and schedules
        // another discard. Neither operation runs under the UI's stop/reset lock.
        if (discardBefore != null) source.discardBufferedAudio(discardBefore)
        val started = nowMs()
        val pcm = source.read() ?: return false
        try {
            if (pcm.size != Segmenter.FRAME_SAMPLES) return false
            val silenced = source.inputSilenced
            val time = if (silenced) null else source.captureTime(started)
            synchronized(this) {
                if (!current(expected)) return segmenter != null
                if (inputSilenced != silenced) {
                    // Discard a cut phrase, queued work and audio buffered across either edge.
                    // If linked to game mute, require a fresh pair of OPEN observations too.
                    inputSilenced = silenced
                    reset()
                    return segmenter != null
                }
                if (time == null || time.startMs < earliestMs) return true
                when (gameMic) {
                    GameMic.OFF -> push(pcm, time)
                    GameMic.WAITING, GameMic.MUTED -> Unit
                    GameMic.OPEN -> when {
                        source.requiresOpenWindow && time.window != window -> Unit
                        stale(nowMs()) || pending.size >= MAX_FRAMES -> reset()
                        time.endMs <= confirmedMs && pending.isEmpty() -> push(pcm, time)
                        else -> pending.addLast(PendingFrame(time, pcm.copyOf()))
                    }
                }
                return segmenter != null
            }
        } finally {
            pcm.fill(0)
        }
    }

    private companion object {
        const val MAX_GAP_MS = 800L
        const val MAX_FRAMES = (MAX_GAP_MS / Segmenter.FRAME_MS).toInt() + 1
    }
}
