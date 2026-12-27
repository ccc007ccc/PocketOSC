package io.pocketosc.translation

/** Each read transfers an owned 20ms mono PCM16 frame to the caller. Null means capture was lost. */
internal fun interface AudioSource {
    fun open() {}
    fun read(): ShortArray?
    fun close() {}
    /** Called on the capture worker before its first read after an interruption. */
    fun discardBufferedAudio(earliestMs: Long) {}
    fun captureTime(readStartedMs: Long): CaptureTime? = CaptureTime(readStartedMs, readStartedMs + Segmenter.FRAME_MS)
}

internal data class CaptureTime(val startMs: Long, val endMs: Long)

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
) {
    private var generation = 0L
    private var segmenter: Segmenter? = null
    private var earliestMs = 0L
    private var boundary = false
    private var pendingBoundary: Long? = null

    @Synchronized fun start() {
        check(segmenter == null)
        generation++
        earliestMs = nowMs()
        if (generation > 1) pendingBoundary = earliestMs
        segmenter = Segmenter(generation, generation, streaming = true,
            onSilence = { boundary = true }, vad = vad)
    }

    /** Drop all unfinished audio, including a pending read and frames buffered by the device. */
    @Synchronized fun reset(): Long? {
        if (segmenter == null) return null
        stop()
        start()
        return generation
    }

    @Synchronized fun stop() {
        val active = segmenter ?: return
        segmenter = null
        boundary = false
        active.clear()
        onCancel(generation)
    }

    @Synchronized fun current(expected: Long) = segmenter != null && generation == expected

    @Synchronized fun deliver(expected: Long, send: () -> Boolean) = current(expected) && send()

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
            val time = source.captureTime(started) ?: return true
            synchronized(this) {
                if (!current(expected) || time.startMs < earliestMs) return segmenter != null
                val segment = checkNotNull(segmenter).push(pcm, time.startMs)
                if (boundary) {
                    boundary = false
                    onSilence(expected)
                }
                if (segment != null) {
                    if (current(expected)) onSegment(segment) else segment.pcm.fill(0)
                }
                return segmenter != null
            }
        } finally {
            pcm.fill(0)
        }
    }
}
