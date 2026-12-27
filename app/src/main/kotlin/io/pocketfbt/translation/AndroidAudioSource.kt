package io.pocketfbt.translation

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Build
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

/** Used by the authorized game session and the foreground press-to-talk test. */
internal class AndroidAudioSource(private val timestamped: Boolean = true) : AudioSource {
    private val recorder = AtomicReference<AudioRecord?>()
    private val timestamp = AudioTimestamp()
    private var framesRead = 0L
    private var observedDevice: Int? = null
    private var lastStatusFrame = 0L
    private var lastCapture: CaptureTime? = null
    private var lastValidTimestamp = 0L

    @SuppressLint("MissingPermission")
    override fun open() {
        check(recorder.get() == null)
        val minBytes = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBytes > 0)
        val next = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .apply { if (Build.VERSION.SDK_INT >= 30) setPrivacySensitive(true) }
            .setBufferSizeInBytes(maxOf(minBytes, 4 * Segmenter.FRAME_SAMPLES * 2)).build()
        try {
            check(next.state == AudioRecord.STATE_INITIALIZED && next.sampleRate == RATE && next.channelCount == 1)
            next.startRecording()
            check(next.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            framesRead = 0
            lastStatusFrame = 0
            observedDevice = null
            lastCapture = null
            lastValidTimestamp = System.nanoTime()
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
            if (n < 0 || recorder.get() !== current || System.nanoTime() >= expires) return false
            // Never hold up service teardown waiting for a device to provide a blocking read.
            if (n == 0) LockSupport.parkNanos(3_000_000L)
            offset += n
        }
        framesRead += pcm.size
        if (start >= lastStatusFrame) {
            lastStatusFrame = start + RATE / 10
            if (current.recordingState != AudioRecord.RECORDSTATE_RECORDING) return false
            if (Build.VERSION.SDK_INT >= 29 && current.activeRecordingConfiguration?.isClientSilenced == true) return false
            val device = current.routedDevice?.id
            if (observedDevice != null && device != observedDevice) return false
            observedDevice = device
        }
        // A fresh recorder strictly scoped to a single press needs no OSC time correlation.
        if (!timestamped) return true
        val measured = current.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
        val now = System.nanoTime()
        lastCapture = if (measured) audioFrameTime(start, timestamp.framePosition, timestamp.nanoTime, now) else null
        if (lastCapture != null) lastValidTimestamp = now
        else if (now - lastValidTimestamp > 1_000_000_000L) return false
        return true
    }

    override fun captureTime(readStartedMs: Long) = lastCapture

    override fun close() {
        recorder.getAndSet(null)?.let {
            runCatching { it.stop() }
            it.release()
        }
    }

    companion object { const val RATE = 16_000 }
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
