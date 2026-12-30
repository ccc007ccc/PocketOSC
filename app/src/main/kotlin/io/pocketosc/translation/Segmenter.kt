package io.pocketosc.translation

/** WEAK is a possible voice, SPEECH is a confident voice even in a short reply. */
internal enum class Vad { SILENCE, WEAK, SPEECH }

/** Owned mono PCM16 and its half-open interval on the capture clock. */
internal class AudioSegment(
    override val generation: Long,
    val turnId: Long,
    override val startMs: Long,
    override val endMs: Long,
    val pcm: ShortArray,
    override val overlapMs: Int,
    override val reason: End,
) : SpeechInput {
    override val reservedSamples get() = pcm.size
    override fun release() = pcm.fill(0)

    enum class End { SILENCE, PAUSE, HARD_LIMIT, MUTED }
}

/** Keep only the onset window and pre-roll, or at most one audio segment. */
internal class Segmenter(
    private val generation: Long,
    private val turnId: Long,
    private val streaming: Boolean = false,
    private val onSilence: () -> Unit = {},
    private val onStream: ((SpeechStream) -> Unit)? = null,
    private val earliestStreamMs: Long = Long.MIN_VALUE,
    preferPauses: Boolean = false,
    private val vad: (ShortArray) -> Vad,
) {
    private class Frame(val startMs: Long, val pcm: ShortArray, val voice: Vad)

    // Offline frame engines can preview before the cut. Allow a phrase to finish naturally,
    // keeping the previous short deadline for batch engines and billable cloud requests.
    private val waitForPause = onStream != null && preferPauses
    private val limitFrames = (if (waitForPause) OFFLINE_STREAM_MS else STREAM_SEGMENT_MS) / FRAME_MS
    private val earliestHardCut = limitFrames - QUIET_WINDOW + 1
    private val frames = ArrayDeque<Frame>()
    private var speechStart = -1
    private var silentFrames = 0
    private var overlap = 0
    private var silenceSinceSpeech = 0
    private var blockHasSpeech = false
    private var active: SpeechStream? = null
    private var sent = 0

    init { require(onStream == null || streaming) }

    fun push(pcm: ShortArray, startMs: Long): AudioSegment? {
        require(pcm.size == FRAME_SAMPLES)
        val voice = vad(pcm)
        // Use the audio clock to recognize silence even if ASR or translation is still busy.
        if (streaming && blockHasSpeech) {
            silenceSinceSpeech = if (voice == Vad.SILENCE) silenceSinceSpeech + 1 else 0
            if (silenceSinceSpeech >= STREAM_SILENCE_MS / FRAME_MS) {
                blockHasSpeech = false
                onSilence()
            }
        }
        frames.addLast(Frame(startMs, pcm.copyOf(), voice))
        if (speechStart < 0 && !detectOnset()) return null

        silentFrames = if (voice == Vad.SILENCE) silentFrames + 1 else 0
        val speechMs = (frames.size - speechStart - silentFrames) * FRAME_MS
        val silenceMs = silentFrames * FRAME_MS
        val reason = when {
            streaming && silenceMs >= 320 -> AudioSegment.End.SILENCE
            waitForPause && speechMs >= STREAM_SEGMENT_MS && silenceMs >= 240 -> AudioSegment.End.SILENCE
            streaming && frames.size >= limitFrames -> AudioSegment.End.HARD_LIMIT
            streaming -> null
            speechMs >= 4_000 && silenceMs >= 250 -> AudioSegment.End.PAUSE
            silenceMs >= 550 -> AudioSegment.End.SILENCE
            frames.size * FRAME_MS >= 8_000 -> AudioSegment.End.HARD_LIMIT
            else -> null
        }
        if (reason != null) return split(reason)
        if (onStream != null && startMs + FRAME_MS >= earliestStreamMs) {
            // A quiet hard cut can move back by 24 frames. Silence beyond the allowed
            // tail also stays private until a later voiced frame makes it internal.
            val safeEnd = minOf(earliestHardCut, frames.size - maxOf(0, silentFrames - TAIL))
            if (active != null || hasVoice(safeEnd)) streamThrough(safeEnd)?.let(onStream)
        }
        return null
    }

    /** Copy a provisional reading without moving the next stable segment's cut point. */
    fun preview(minMs: Int): AudioSegment? {
        if (onStream != null || speechStart < 0 || (frames.size - overlap) * FRAME_MS < minMs ||
            silentFrames > 0 || !hasVoice(frames.size)) return null
        return copyAudio(frames.size, AudioSegment.End.PAUSE)
    }

    /** Flush a dictation or confirmed pre-mute speech. Stopping live captions always calls clear(). */
    fun finish(): AudioSegment? {
        if (speechStart >= 0) return split(AudioSegment.End.MUTED)
        clear()
        return null
    }

    fun clear() {
        active?.release()
        active = null
        sent = 0
        while (frames.isNotEmpty()) frames.removeFirst().pcm.fill(0)
        speechStart = -1
        silentFrames = 0
        overlap = 0
        silenceSinceSpeech = 0
        blockHasSpeech = false
    }

    private fun detectOnset(): Boolean {
        var first = frames.size
        var votes = 0
        for (i in maxOf(0, frames.size - 5) until frames.size) {
            if (frames[i].voice != Vad.SILENCE) {
                first = minOf(first, i)
                votes++
            }
        }
        // Preserve 200ms *before* the candidate, not including the 3-of-5 votes.
        while (first > PRE_ROLL) {
            frames.removeFirst().pcm.fill(0)
            first--
        }
        if (votes < 3) return false
        speechStart = first
        return true
    }

    private fun hasVoice(end: Int): Boolean {
        var weakMs = 0
        // Neither pre-roll nor a repeated hard-cut prefix can justify another result.
        for (i in speechStart until end) {
            when (frames[i].voice) {
                Vad.SPEECH -> return true
                Vad.WEAK -> weakMs += FRAME_MS
                Vad.SILENCE -> Unit
            }
        }
        return weakMs >= 180
    }

    private fun copyAudio(end: Int, reason: AudioSegment.End): AudioSegment {
        val pcm = ShortArray(end * FRAME_SAMPLES)
        for (i in 0 until end) frames[i].pcm.copyInto(pcm, i * FRAME_SAMPLES)
        return AudioSegment(generation, turnId, frames.first().startMs, frames[end - 1].startMs + FRAME_MS,
            pcm, overlap * FRAME_MS, reason)
    }

    /** Returns a stream only once. Dispatch it after mutating the segmenter so a full
     * downstream queue can safely reset the gate from the callback. */
    private fun streamThrough(end: Int): SpeechStream? {
        check(end >= sent)
        val created = if (active == null) SpeechStream(generation, frames.first().startMs, overlap * FRAME_MS, limitFrames) else null
        if (created != null) active = created
        val destination = checkNotNull(active)
        while (sent < end) {
            val frame = frames[sent++]
            destination.append(frame.pcm, frame.startMs)
        }
        return created
    }

    private fun split(reason: AudioSegment.End): AudioSegment? {
        val hard = reason == AudioSegment.End.HARD_LIMIT
        val end = if (hard) quietCut() else frames.size - maxOf(0, silentFrames - TAIL)
        val voiced = hasVoice(end)
        val segment = if (voiced && onStream == null) copyAudio(end, reason) else null
        val created = if (voiced && onStream != null) streamThrough(end) else null
        if (voiced) active?.finish(reason) else active?.release()
        active = null
        sent = 0
        if (streaming && voiced) {
            blockHasSpeech = true
            silenceSinceSpeech = silentFrames
        }

        if (hard) {
            // Keep the overlap AND everything already read after the selected cut.
            repeat(end - OVERLAP) { frames.removeFirst().pcm.fill(0) }
            overlap = OVERLAP
            speechStart = overlap
            silentFrames = minOf(silentFrames, frames.size - overlap)
        } else {
            // Only unreported silence may become pre-roll for a later sentence.
            val keep = if (reason == AudioSegment.End.MUTED) 0 else minOf(PRE_ROLL, frames.size - end)
            repeat(frames.size - keep) { frames.removeFirst().pcm.fill(0) }
            overlap = 0
            speechStart = -1
            silentFrames = 0
        }
        if (created != null) onStream?.invoke(created)
        return segment
    }

    /** Prefer the latest equally quiet frame. Accumulate PCM16 power in Long. */
    private fun quietCut(): Int {
        val candidates = frames.lastIndex downTo frames.size - QUIET_WINDOW
        return candidates.minBy { i -> frames[i].pcm.sumOf { it.toLong() * it } } + 1
    }

    companion object {
        const val FRAME_MS = 20
        const val FRAME_SAMPLES = 16_000 * FRAME_MS / 1_000
        const val STREAM_SEGMENT_MS = 3_000
        const val STREAM_SILENCE_MS = 900
        private const val QUIET_WINDOW = 500 / FRAME_MS
        private const val OFFLINE_STREAM_MS = 6_000
        private const val PRE_ROLL = 200 / FRAME_MS
        private const val TAIL = 120 / FRAME_MS
        private const val OVERLAP = 200 / FRAME_MS
    }
}
