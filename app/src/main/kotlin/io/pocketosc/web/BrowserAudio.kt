package io.pocketosc.web

import io.pocketosc.translation.AudioSource
import io.pocketosc.translation.CaptureTime
import io.pocketosc.translation.Segmenter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A single browser microphone. One producer on the main thread and one capture worker.
 * Sequence numbers count 20 ms frames. A gap, an overrun or a timeout ends the take.
 */
internal class BrowserAudio(
    override val requiresOpenWindow: Boolean = false,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
) : AudioSource {
    private class Frame(val pcm: ShortArray, val time: CaptureTime)
    private val end = Frame(shortArrayOf(), CaptureTime(0, 0))
    private val pending = ArrayBlockingQueue<Frame>(41) // 800 ms and one end marker.
    private var next = 0
    private var origin = 0L
    private var received = now()
    private var finishing = false
    @Volatile private var closed = false
    private var drained = false
    private var capture: CaptureTime? = null

    @Synchronized fun alive(): Boolean = !closed && !finishing && now() - received < TIMEOUT_MS

    @Synchronized fun accept(sequence: Int, data: ByteArray, window: Long = -1L): Boolean {
        val frames = data.size / FRAME_BYTES
        val arrival = now()
        if (requiresOpenWindow != (window >= 0)) return false
        if (!alive() || sequence != next || frames !in 1..9 || data.size % FRAME_BYTES != 0 ||
            pending.remainingCapacity() <= frames) return false
        if (sequence == 0) origin = maxOf(received, arrival - frames * Segmenter.FRAME_MS)
        val start = origin + next.toLong() * Segmenter.FRAME_MS
        // Don't replay a backlog after a browser pause, or admit faster-than-real-time input.
        if (arrival - start !in -300L..1_200L) return false
        val samples = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        repeat(frames) { index ->
            val pcm = ShortArray(Segmenter.FRAME_SAMPLES)
            samples.get(pcm)
            val at = start + index * Segmenter.FRAME_MS
            val until = at + Segmenter.FRAME_MS
            // The sample clock gives pacing, not proof that the game mic was still open.
            // Require a confirmation requested after receipt of the whole remote batch.
            val time = if (requiresOpenWindow) CaptureTime(at, maxOf(until, arrival + 1L), window)
                else CaptureTime(at, until)
            pending.add(Frame(pcm, time))
        }
        next += frames
        received = arrival
        return true
    }

    /** Only an acknowledged end after all packets is a normal end of dictation. */
    @Synchronized fun finish(sequence: Int): Boolean {
        if (sequence != next || !alive()) return false
        finishing = true
        pending.add(end)
        return true
    }

    override fun read(): ShortArray? {
        if (closed) return null
        val frame = pending.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: return null
        if (frame === end) {
            drained = !closed
            return null
        }
        if (closed || now() - frame.time.startMs > 1_500L) {
            frame.pcm.fill(0)
            return null
        }
        capture = frame.time
        return frame.pcm
    }

    override fun endOfInput() = drained
    override fun captureTime(readStartedMs: Long) = capture

    override fun discardBufferedAudio(earliestMs: Long) {
        while (true) {
            val frame = pending.peek() ?: return
            if (frame === end || frame.time.startMs >= earliestMs) return
            if (pending.remove(frame)) frame.pcm.fill(0)
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        while (true) (pending.poll() ?: break).pcm.fill(0)
        pending.add(end)
    }

    private companion object {
        const val TIMEOUT_MS = 3_500L
        const val FRAME_BYTES = Segmenter.FRAME_SAMPLES * 2
    }
}
