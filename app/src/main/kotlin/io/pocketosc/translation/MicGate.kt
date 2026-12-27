package io.pocketosc.translation

/** Each read transfers an owned 20ms mono PCM16 frame to the caller. Null means capture was lost. */
internal fun interface AudioSource {
    fun open() {}
    fun read(): ShortArray?
    fun close() {}
    fun captureTime(readStartedMs: Long): CaptureTime? = CaptureTime(readStartedMs, readStartedMs + Segmenter.FRAME_MS)
}

internal data class CaptureTime(val startMs: Long, val endMs: Long)

/**
 * User actions own the source; game events only gate processing. The capture clock is
 * monotonic in milliseconds. Callbacks run inline and should only enqueue/cancel work.
 */
internal class MicGate(
    private val source: AudioSource,
    private val nowMs: () -> Long,
    private val vad: (ShortArray) -> Vad,
    private val onSegment: (AudioSegment) -> Unit,
    private val onCancel: (Long) -> Unit = {},
    private val mode: Mode = Mode.CHANGES_ONLY,
    private val ownsSource: Boolean = true,
    private val onTurnClosed: (Long, Long) -> Unit = { _, _ -> },
    private val onSpeechSilence: ((Long, Long) -> Unit)? = null,
) {
    enum class State { STOPPED, WAITING_FOR_STATUS, MUTED, OPEN }
    enum class Mode { CHANGES_ONLY, VERIFIED }

    @Volatile var state = State.STOPPED
        private set
    @Volatile var generation = 0L
        private set
    private var verified = false
    private var verifiedUntilMs = 0L
    private var session = 0L
    private var turnId = 0L
    private var segmenter: Segmenter? = null
    private var startedMs = 0L
    private var lastSignalMs = 0L
    private var deadlineMs = 0L
    private var openedMs = 0L
    private var tailUntilMs = 0L

    @Synchronized fun start() {
        if (state != State.STOPPED) return
        if (ownsSource) try {
            source.open()
        } catch (e: Exception) {
            source.close()
            throw e
        }
        session++
        generation++
        startedMs = nowMs()
        lastSignalMs = Long.MIN_VALUE
        verified = false
        verifiedUntilMs = 0L
        state = State.WAITING_FOR_STATUS
    }

    /**
     * For asynchronous checks capture the generation and observation (query start) time
     * before dispatch. An old reply must never reopen a turn after a newer mute.
     * VERIFIED assumes fresh, trusted updates; a changes-only duplicate is not a heartbeat.
     */
    @Synchronized fun signal(event: MicSignal, expectedGeneration: Long? = null, observedMs: Long? = null,
                             receivedMs: Long? = null, fromQuery: Boolean = mode == Mode.VERIFIED) {
        val now = nowMs()
        expire(now)
        if (state == State.STOPPED || expectedGeneration != null && expectedGeneration != generation) return
        val earliest = maxOf(startedMs, lastSignalMs)
        if (receivedMs != null && receivedMs !in earliest..now) return
        if (observedMs != null) {
            if (observedMs !in earliest..now) return
            // A tie may confirm an open mic, but must never undo a mute or invalidation.
            if (observedMs == lastSignalMs && event == MicSignal.OPEN && state != State.OPEN) return
        }
        // Once OSCQuery has proved available, only a fresh read may extend the deadline.
        // Never fall back to an old OPEN event during an outage or after an avatar switch.
        if (verified && !fromQuery && event == MicSignal.OPEN &&
            (state == State.WAITING_FOR_STATUS || now >= verifiedUntilMs)) return
        lastSignalMs = observedMs ?: receivedMs ?: now
        if (fromQuery && event != MicSignal.AVATAR_CHANGED) {
            verified = true
            verifiedUntilMs = lastSignalMs + VERIFIED_MS
        }
        when (event) {
            MicSignal.AVATAR_CHANGED -> cancel(State.WAITING_FOR_STATUS)
            MicSignal.MUTED -> {
                val closing = segmenter
                segmenter = null
                if (state == State.OPEN) tailUntilMs = now + TAIL_MS
                state = State.MUTED
                closing?.finish()?.let(onSegment)
                if (closing != null) onTurnClosed(generation, turnId)
            }
            MicSignal.OPEN -> {
                if (state != State.OPEN) {
                    if (tailUntilMs != 0L) cancel(State.MUTED)
                    turnId++
                    segmenter = Segmenter(generation, turnId, streaming = onSpeechSilence != null,
                        onSilence = { onSpeechSilence?.invoke(generation, turnId) }, vad = vad)
                    // Network timestamps are truncated to milliseconds. Reject the ambiguous first millisecond.
                    openedMs = receivedMs?.plus(1) ?: lastSignalMs
                    deadlineMs = lastSignalMs + CHANGES_ONLY_MS
                    state = State.OPEN
                }
                if (verified) deadlineMs = verifiedUntilMs
                expire(now)
            }
        }
    }

    /** A single OSC packet can contain several transitions. Never admit audio in between them. */
    @Synchronized fun signals(events: List<MicSignal>, receivedMs: Long) {
        events.forEach { signal(it, receivedMs = receivedMs, fromQuery = false) }
    }

    /** Only the source read runs outside the state lock, so even close + reopen is visible. */
    fun read() {
        val started: Long
        val readSession: Long
        val readGeneration: Long
        val readTurn: Long
        synchronized(this) {
            if (state == State.STOPPED) return
            started = nowMs()
            expire(started)
            readSession = session
            readGeneration = generation
            readTurn = turnId
        }
        var pcm: ShortArray? = null
        try {
            pcm = source.read()
            val capture = source.captureTime(started)
            synchronized(this) {
                if (session != readSession || state == State.STOPPED) return
                if (pcm == null || pcm.size != Segmenter.FRAME_SAMPLES) {
                    stop()
                    return
                }
                expire(nowMs())
                if (state != State.OPEN || generation != readGeneration || turnId != readTurn) return
                if (capture == null || capture.startMs < openedMs || capture.endMs > deadlineMs) return
                segmenter?.push(pcm, capture.startMs)?.let(onSegment)
            }
        } catch (e: Exception) {
            synchronized(this) {
                if (session != readSession || state == State.STOPPED) return
                stop()
            }
            throw e
        } finally { pcm?.fill(0) }
    }

    /** Drive timeouts even if no signal arrives and the source is blocked. */
    @Synchronized fun tick() = expire(nowMs())

    /** Freshness starts at request time. Audio is admitted only after the reply is received. */
    @Synchronized fun verifiedSignals(events: List<MicSignal>, observedMs: Long) {
        val receivedMs = nowMs()
        events.forEach { signal(it, observedMs = observedMs, receivedMs = receivedMs, fromQuery = true) }
    }

    @Synchronized fun mayFinish(expectedGeneration: Long): Boolean {
        expire(nowMs())
        return expectedGeneration == generation && (state == State.OPEN || state == State.MUTED && tailUntilMs != 0L)
    }

    /** Serialize sending with state changes. A tail contains only frames accepted while open. */
    @Synchronized fun deliver(expectedGeneration: Long, send: () -> Boolean): Boolean {
        return mayFinish(expectedGeneration) && send()
    }

    private fun expire(now: Long) {
        if (verified && (state == State.OPEN || state == State.MUTED) && now >= verifiedUntilMs) {
            invalidate()
            return
        }
        if (state == State.OPEN && now >= deadlineMs) invalidate()
        if (state == State.MUTED && tailUntilMs != 0L && now >= tailUntilMs) cancel(State.MUTED)
    }

    @Synchronized fun invalidate() {
        if (state != State.STOPPED) {
            lastSignalMs = nowMs()
            cancel(State.WAITING_FOR_STATUS)
        }
    }

    @Synchronized fun stop() {
        if (state == State.STOPPED) return
        try {
            cancel(State.STOPPED)
        } finally {
            if (ownsSource) source.close()
        }
    }

    private fun cancel(next: State) {
        val cancelled = generation
        generation++
        tailUntilMs = 0L
        segmenter?.clear()
        segmenter = null
        state = next
        onCancel(cancelled)
    }

    private companion object {
        const val CHANGES_ONLY_MS = 12_000L
        const val VERIFIED_MS = 2_500L
        const val TAIL_MS = 20_000L
    }
}
