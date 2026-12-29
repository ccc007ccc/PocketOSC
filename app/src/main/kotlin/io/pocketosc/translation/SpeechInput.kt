package io.pocketosc.translation

import kotlinx.coroutines.channels.Channel

/** One ordered recognition job. A stream is queued at voice onset, a batch at its end. */
internal sealed interface SpeechInput {
    val generation: Long
    val startMs: Long
    val endMs: Long
    val overlapMs: Int
    val reason: AudioSegment.End?
    val reservedSamples: Int
    fun release()
}

/** Single producer (the gated capture worker), single consumer (the recognition worker).
 * The channel can hold exactly one bounded segment even when opening a service takes a while. */
internal class SpeechStream(
    override val generation: Long,
    override val startMs: Long,
    override val overlapMs: Int,
) : SpeechInput {
    private val capacity = Segmenter.STREAM_SEGMENT_MS / Segmenter.FRAME_MS
    override val reservedSamples = capacity * Segmenter.FRAME_SAMPLES
    @Volatile override var endMs = startMs
        private set
    @Volatile override var reason: AudioSegment.End? = null
        private set
    private val frames = Channel<ShortArray>(capacity, onUndeliveredElement = { it.fill(0) })

    fun append(pcm: ShortArray, start: Long) {
        val owned = pcm.copyOf()
        endMs = start + Segmenter.FRAME_MS
        if (frames.trySend(owned).isFailure) {
            owned.fill(0)
            release()
        }
    }

    fun finish(end: AudioSegment.End) {
        reason = end
        frames.close()
    }

    suspend fun consume(send: suspend (ShortArray) -> Unit) {
        for (pcm in frames) {
            try { send(pcm) } finally { pcm.fill(0) }
        }
        checkNotNull(reason) { "Incomplete capture" }
    }

    override fun release() {
        frames.cancel()
    }
}
