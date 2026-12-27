package io.pocketfbt.translation

import kotlin.math.abs
import kotlin.math.log10

/**
 * One PCM16 pass for speech detection and the local microphone meter. Only call
 * after the game gate or a held dictation gesture has admitted the entire frame.
 * Keep a number, never a reference to the recording. The UI samples at 12–14 Hz.
 */
internal class SpeechMeter {
    @Volatile var level = 0f
        private set

    fun accept(pcm: ShortArray): Vad {
        require(pcm.size == Segmenter.FRAME_SAMPLES)
        var power = 0L
        var peak = 0
        for (sample in pcm) {
            val value = abs(sample.toInt())
            power += value.toLong() * value
            peak = maxOf(peak, value)
        }
        val mean = power.toDouble() / pcm.size
        // Logarithmic response between roughly -54 dBFS and -8 dBFS.
        val relative = ((10.0 * log10(mean.coerceAtLeast(1.0)) - 36) / 46).toFloat().coerceIn(0f, 1f)
        level = maxOf(relative, level * .84f)
        return when {
            mean >= 450 * 450 && peak >= 900 -> Vad.SPEECH
            mean >= 150 * 150 && peak >= 300 -> Vad.WEAK
            else -> Vad.SILENCE
        }
    }

    fun reset() { level = 0f }
}
