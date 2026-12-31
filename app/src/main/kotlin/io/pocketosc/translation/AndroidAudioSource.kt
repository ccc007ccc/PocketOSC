package io.pocketosc.translation

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Build
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

/** Used by the caption service and foreground dictation. */
internal class AndroidAudioSource(
    private val timestamped: Boolean = true,
    waitForInput: Boolean = false,
) : AudioSource {
    private val state = AndroidInputState(waitForInput)
    override val inputSilenced get() = state.waiting
    private val recorder = AtomicReference<AudioRecord?>()
    private val timestamp = AudioTimestamp()
    private var framesRead = 0L
    private var lastStatusFrame = 0L
    private var lastCapture: CaptureTime? = null
    private var clock: AudioFrameClock? = null
    private var canQueryTimestamp = true

    @SuppressLint("MissingPermission")
    override fun open() {
        check(recorder.get() == null)
        val minBytes = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBytes > 0)
        val bufferBytes = maxOf(minBytes, 4 * Segmenter.FRAME_SAMPLES * 2)
        val next = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .apply { if (Build.VERSION.SDK_INT >= 30) setPrivacySensitive(true) }
            .setBufferSizeInBytes(bufferBytes).build()
        try {
            check(next.state == AudioRecord.STATE_INITIALIZED && next.sampleRate == RATE && next.channelCount == 1)
            next.startRecording()
            check(next.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            framesRead = 0
            lastStatusFrame = 0
            state.reset()
            lastCapture = null
            canQueryTimestamp = true
            // The platform can enlarge our requested buffer. One mono PCM16 frame is two bytes.
            clock = if (timestamped) AudioFrameClock(maxOf(next.bufferSizeInFrames, bufferBytes / 2)) else null
            recorder.set(next)
        } catch (e: Exception) {
            next.release()
            throw e
        }
    }

    override fun read(): ShortArray? {
        val current = recorder.get() ?: return null
        val pcm = ShortArray(Segmenter.FRAME_SAMPLES)
        var transferred = false
        try {
            transferred = readFrame(current, pcm)
            return if (transferred) pcm else null
        } finally {
            // Failed and partial reads never reach the caller's wipe-on-consume path.
            if (!transferred) pcm.fill(0)
        }
    }

    private fun readFrame(current: AudioRecord, pcm: ShortArray): Boolean {
        val start = framesRead
        var offset = 0
        val expires = System.nanoTime() + 250_000_000L
        while (offset < pcm.size) {
            val n = current.read(pcm, offset, pcm.size - offset, AudioRecord.READ_NON_BLOCKING)
            if (n < 0 || recorder.get() !== current) return false
            offset += n
            if (System.nanoTime() >= expires) {
                // A window switch can temporarily stall the device. Mark a discontinuity
                // instead of passing partial or delayed samples into a later sentence.
                framesRead += offset
                lastStatusFrame = framesRead
                lastCapture = null
                pcm.fill(0)
                return checkInput(current, stalled = true)
            }
            // Never hold up service teardown waiting for a device to provide a blocking read.
            if (n == 0) LockSupport.parkNanos(if (inputSilenced) 15_000_000L else 3_000_000L)
        }
        framesRead += pcm.size
        if (start >= lastStatusFrame) {
            lastStatusFrame = start + RATE / 10
            if (!checkInput(current, stalled = false)) return false
        }
        if (inputSilenced) return true
        // Dictation has a fresh recorder per press. Captions also discard audio older than a reset.
        if (!timestamped) return true
        val status = if (!canQueryTimestamp) AudioRecord.ERROR else try {
            current.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC)
        } catch (_: UnsupportedOperationException) {
            canQueryTimestamp = false
            AudioRecord.ERROR
        }
        if (status == AudioRecord.ERROR_DEAD_OBJECT) return false
        lastCapture = if (status == AudioRecord.SUCCESS)
            audioFrameTime(start, timestamp.framePosition, timestamp.nanoTime, System.nanoTime()) else null
        return true
    }

    private fun checkInput(current: AudioRecord, stalled: Boolean): Boolean {
        if (current.recordingState != AudioRecord.RECORDSTATE_RECORDING) return false
        val silenced = if (Build.VERSION.SDK_INT >= 29) current.activeRecordingConfiguration?.isClientSilenced else null
        return state.update(silenced, current.routedDevice?.id, stalled)
    }

    override fun discardBufferedAudio(earliestMs: Long) { clock?.discardBufferedAudio(earliestMs) }

    override fun captureTime(readStartedMs: Long) =
        clock?.time(lastCapture, readStartedMs, System.nanoTime() / 1_000_000L)

    override fun close() {
        clock = null
        recorder.getAndSet(null)?.let {
            runCatching { it.stop() }
            it.release()
        }
    }

    companion object { const val RATE = 16_000 }
}

/** Only an explicit system mute permits an indefinite wait. A missing status cannot undo
 * that mute. A different physical input always requires the user to start a new session. */
internal class AndroidInputState(private val waitForInput: Boolean) {
    private var device: Int? = null
    private var silenced = false
    private var stalls = 0
    private var missingRouteChecks = 0
    val waiting get() = silenced || stalls > 0 || missingRouteChecks > 0

    fun reset() {
        device = null
        silenced = false
        stalls = 0
        missingRouteChecks = 0
    }

    fun update(muted: Boolean?, routed: Int?, stalled: Boolean): Boolean {
        if (!waitForInput && (muted == true || stalled)) return false
        if (muted != null) silenced = muted
        // A stalled read is 250 ms. End a dead stream after four consecutive timeouts.
        stalls = if (stalled && muted != true) stalls + 1 else 0
        if (stalls >= 4) return false
        if (device != null && routed == null) {
            // The system can clear the mute flag before reporting the route again.
            // Drop every frame until the same device returns. Status is probed at 10 Hz.
            if (!waitForInput) return false
            missingRouteChecks = if (silenced) 0 else missingRouteChecks + 1
            return missingRouteChecks < 10
        }
        missingRouteChecks = 0
        if (device != null && device != routed) return false
        device = routed
        return true
    }
}

/**
 * AudioRecord timestamps are optional on some input routes. Only the capture worker touches
 * this clock. A fresh recording has no previous audio. After a reset we trust measured times
 * immediately, but require a full recorder buffer plus one frame to pass before estimating.
 */
internal class AudioFrameClock(private val bufferSamples: Int) {
    private val bufferMs = (bufferSamples * 1_000L + AndroidAudioSource.RATE - 1) / AndroidAudioSource.RATE
    private var unverifiedSamples = 0L
    private var earliestMs = Long.MIN_VALUE
    private var nextStartMs: Long? = null

    fun discardBufferedAudio(earliestMs: Long) {
        this.earliestMs = earliestMs
        unverifiedSamples = bufferSamples.toLong() + Segmenter.FRAME_SAMPLES
        nextStartMs = null
    }

    fun time(measured: CaptureTime?, readStartedMs: Long, nowMs: Long): CaptureTime? {
        val buffered = unverifiedSamples > 0
        if (buffered) unverifiedSamples -= Segmenter.FRAME_SAMPLES
        if (measured != null) {
            // A fresh measured frame proves the FIFO has passed the boundary, even if the
            // timestamp becomes unavailable again on the very next read.
            if (measured.startMs >= earliestMs) {
                unverifiedSamples = 0
                nextStartMs = measured.startMs + Segmenter.FRAME_MS
            }
            return measured // MicGate still rejects old measured frames.
        }
        if (buffered) return null
        // Keep cadence through scheduling jitter, bounded by what can still be in AudioRecord.
        val latest = nowMs - Segmenter.FRAME_MS
        val start = (nextStartMs ?: readStartedMs).coerceIn(latest - bufferMs, latest)
        val end = start + Segmenter.FRAME_MS
        nextStartMs = end
        return CaptureTime(start, end)
    }
}

/** Map the sequential read cursor to capture time. Reject missing, old and implausible timestamps. */
internal fun audioFrameTime(readFrame: Long, anchorFrame: Long, anchorNano: Long, nowNano: Long): CaptureTime? {
    if (readFrame < 0 || anchorFrame < 0 || anchorNano <= 0 || anchorNano > nowNano || nowNano - anchorNano > 500_000_000L) return null
    val delta = readFrame - anchorFrame
    if (delta !in -16_000..16_000) return null
    val startNano = anchorNano + delta * 62_500L
    val endNano = startNano + Segmenter.FRAME_MS * 1_000_000L
    if (startNano <= 0 || endNano > nowNano + 5_000_000L || nowNano - startNano > 500_000_000L) return null
    return CaptureTime(startNano / 1_000_000, (endNano + 999_999) / 1_000_000)
}
