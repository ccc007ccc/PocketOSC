package io.pocketosc.online

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Local media volume only. ASR and translation may fail together on the same connection. */
internal class OnlineChime(private val scope: CoroutineScope) {
    private var nextMs = Long.MIN_VALUE

    fun play() {
        val now = System.nanoTime() / 1_000_000L
        if (now < nextMs) return
        nextMs = now + 6_000L
        scope.launch(Dispatchers.IO) {
            try { playOnce() } catch (_: RuntimeException) {
                ensureActive() // Unavailable audio output must never interrupt model recovery.
            }
        }
    }

    companion object {
        private const val RATE = 24_000

        /** Run on IO. Instrumentation can exercise the audio device at zero track gain. */
        internal suspend fun playOnce(gain: Float = 1f): Int {
            val samples = ding()
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
            try {
                check(track.setVolume(gain) == AudioTrack.SUCCESS)
                check(track.write(samples, 0, samples.size) == samples.size)
                currentCoroutineContext().ensureActive()
                track.play()
                delay(400) // Include output latency before releasing this one-shot track.
                return track.playbackHeadPosition
            } finally { track.release() }
        }

        /** A single soft strike with a short attack and a fading upper partial. */
        internal fun ding() = ShortArray(RATE * 16 / 100) { i ->
            val t = i.toDouble() / RATE
            val envelope = minOf(1.0, t / .003, (.16 - t) / .01) * exp(-25 * t)
            val tone = sin(2 * PI * 1_175 * t) + .18 * exp(-32 * t) * sin(2 * PI * 2_470 * t)
            (5_400 * envelope * tone).toInt().toShort()
        }
    }
}
