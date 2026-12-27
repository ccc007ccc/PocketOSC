package io.pocketfbt.translation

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
    private val cancelOnMute: Boolean = false,
    private val onTurnClosed: (Long, Long) -> Unit = { _, _ -> },
    private val ownsSource: Boolean = true,
    private val onSpeechSilence: ((Long, Long) -> Unit)? = null,
) {
    enum class State { STOPPED, WAITING_FOR_MUTE, MUTED, OPEN }
    enum class Mode { CHANGES_ONLY, VERIFIED }

    @Volatile var state = State.STOPPED
        private set
    @Volatile var generation = 0L
        private set
    private var session = 0L
    private var turnId = 0L
    private var segmenter: Segmenter? = null
    private var lastSignalMs = 0L
    private var deadlineMs = 0L
    private var openedMs = 0L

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
        lastSignalMs = nowMs()
        state = State.WAITING_FOR_MUTE
    }

    /**
     * For asynchronous checks capture the generation and observation (query start) time
     * before dispatch. An old reply must never reopen a turn after a newer mute.
     * VERIFIED assumes fresh, trusted updates; a changes-only duplicate is not a heartbeat.
     */
    @Synchronized fun signal(event: MicSignal, expectedGeneration: Long? = null, observedMs: Long? = null, receivedMs: Long? = null) {
        val now = nowMs()
        expire(now)
        if (state == State.STOPPED || expectedGeneration != null && expectedGeneration != generation) return
        if (receivedMs != null && receivedMs !in lastSignalMs..now) return
        if (observedMs != null) {
            if (observedMs !in lastSignalMs..now) return
            // A millisecond tie is ambiguous: a delayed OPEN must never beat a mute.
            if (observedMs == lastSignalMs && event == MicSignal.OPEN) return
        }
        lastSignalMs = observedMs ?: receivedMs ?: now
        when (event) {
            MicSignal.AVATAR_CHANGED -> invalidate()
            MicSignal.MUTED -> {
                if (state == State.OPEN && cancelOnMute) {
                    cancel(State.MUTED)
                    return
                }
                val closing = segmenter
                segmenter = null
                state = State.MUTED
                closing?.finish()?.let(onSegment)
                if (closing != null) onTurnClosed(generation, turnId)
            }
            MicSignal.OPEN -> {
                if (state == State.MUTED) {
                    turnId++
                    segmenter = Segmenter(generation, turnId, streaming = onSpeechSilence != null,
                        onSilence = { onSpeechSilence?.invoke(generation, turnId) }, vad = vad)
                    // Network timestamps are truncated to milliseconds. Reject the ambiguous first millisecond.
                    openedMs = lastSignalMs + if (receivedMs == null) 0 else 1
                    deadlineMs = lastSignalMs + 12_000
                    state = State.OPEN
                }
                if (state == State.OPEN && mode == Mode.VERIFIED) deadlineMs = lastSignalMs + 2_500
                expire(now)
            }
        }
    }

    /** A single OSC packet can contain several transitions. Never admit audio in between them. */
    @Synchronized fun signals(events: List<MicSignal>, receivedMs: Long) {
        events.forEach { signal(it, receivedMs = receivedMs) }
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
        val (pcm, capture) = try {
            source.read() to source.captureTime(started)
        } catch (e: Exception) {
            synchronized(this) {
                if (session != readSession || state == State.STOPPED) return
                stop()
            }
            throw e
        }
        try {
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
        } finally { pcm?.fill(0) }
    }

    /** Drive timeouts even if no signal arrives and the source is blocked. */
    @Synchronized fun tick() = expire(nowMs())

    /** Serialize the final packet with a change of generation. Normal mute can finish its tail. */
    @Synchronized fun deliver(expectedGeneration: Long, send: () -> Boolean): Boolean {
        expire(nowMs())
        if (expectedGeneration != generation || state != State.OPEN && state != State.MUTED) return false
        return send()
    }

    private fun expire(now: Long) {
        if (state == State.OPEN && now >= deadlineMs) invalidate()
    }

    @Synchronized fun invalidate() {
        if (state != State.STOPPED) cancel(State.WAITING_FOR_MUTE)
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
        segmenter?.clear()
        segmenter = null
        lastSignalMs = nowMs()
        state = next
        onCancel(cancelled)
    }
}
