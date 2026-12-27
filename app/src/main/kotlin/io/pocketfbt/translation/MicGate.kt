package io.pocketfbt.translation

/** A single reader pulls one 20ms mono PCM16 frame at a time. Null means capture was lost. */
internal fun interface AudioSource {
    fun open() {}
    fun read(): ShortArray?
    fun close() {}
}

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

    @Synchronized fun start() {
        if (state != State.STOPPED) return
        try {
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
    @Synchronized fun signal(event: MicSignal, expectedGeneration: Long? = null, observedMs: Long? = null) {
        val now = nowMs()
        expire(now)
        if (state == State.STOPPED || expectedGeneration != null && expectedGeneration != generation) return
        if (observedMs != null) {
            if (observedMs !in lastSignalMs..now) return
            // A millisecond tie is ambiguous: a delayed OPEN must never beat a mute.
            if (observedMs == lastSignalMs && event == MicSignal.OPEN) return
        }
        lastSignalMs = observedMs ?: now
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
            }
            MicSignal.OPEN -> {
                if (state == State.MUTED) {
                    segmenter = Segmenter(generation, ++turnId, vad)
                    deadlineMs = lastSignalMs + 12_000
                    state = State.OPEN
                }
                if (state == State.OPEN && mode == Mode.VERIFIED) deadlineMs = lastSignalMs + 2_500
                expire(now)
            }
        }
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
        val pcm = try {
            source.read()
        } catch (e: Exception) {
            synchronized(this) {
                if (session != readSession || state == State.STOPPED) return
                stop()
            }
            throw e
        }
        synchronized(this) {
            if (session != readSession || state == State.STOPPED) return
            if (pcm == null || pcm.size != Segmenter.FRAME_SAMPLES) {
                stop()
                return
            }
            expire(nowMs())
            if (state != State.OPEN || generation != readGeneration || turnId != readTurn) return
            if (started + Segmenter.FRAME_MS > deadlineMs) return
            segmenter?.push(pcm, started)?.let(onSegment)
        }
    }

    /** Drive timeouts even if no signal arrives and the source is blocked. */
    @Synchronized fun tick() = expire(nowMs())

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
            source.close()
        }
    }

    private fun cancel(next: State) {
        val cancelled = generation
        generation++
        segmenter = null
        lastSignalMs = nowMs()
        state = next
        onCancel(cancelled)
    }
}
