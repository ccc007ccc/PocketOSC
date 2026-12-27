package io.pocketosc.translation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class SenseVoiceFeaturesTest {
    private fun vector(value: String) = List(560) { value }.joinToString(",")
    private val metadata = mapOf(
        "normalize_samples" to "0", "lfr_window_size" to "7", "lfr_window_shift" to "6",
        "neg_mean" to vector("0"), "inv_stddev" to vector("1"),
    )
    private val frontend = SenseVoiceFeatures(metadata)

    @Test fun silenceAndDcHaveTheSameLogFloorAndIncompleteFramesAreIgnored() {
        val silent = frontend.extract(ShortArray(400))
        assertEquals(560, silent.size)
        silent.forEach { assertEquals(ln(1.1920929e-7f), it, 1e-5f) }
        val dc = ShortArray(559) { Short.MAX_VALUE }.also { it[558] = Short.MIN_VALUE }
        assertArrayEquals(silent, frontend.extract(dc), 0f)
        assertThrows(IllegalArgumentException::class.java) { frontend.extract(ShortArray(399)) }
        assertThrows(IllegalArgumentException::class.java) { frontend.extract(ShortArray(256_001)) }
    }

    @Test fun fftAndMelBandsAgreeWithAnIndependentDirectFourierTransformAtPcmScale() {
        val random = java.util.Random(17)
        val pcm = ShortArray(400) { random.nextInt(65_536).toShort() }
        val actual = frontend.extract(pcm)
        val mean = pcm.average()
        val frame = DoubleArray(400) { i ->
            val emphasized = (pcm[i] - mean) - .97 * (pcm[(i - 1).coerceAtLeast(0)] - mean)
            emphasized * (.54 - .46 * cos(2 * PI * i / 399))
        }
        val power = DoubleArray(257) { k ->
            var x = 0.0
            var y = 0.0
            for (i in frame.indices) {
                val angle = 2 * PI * i * k / 512
                x += frame[i] * cos(angle)
                y += frame[i] * sin(angle)
            }
            x * x + y * y
        }
        fun mel(hz: Double) = 2595 * kotlin.math.log10(1.0 + hz / 700)
        val edges = DoubleArray(82) { mel(20.0) + (mel(8000.0) - mel(20.0)) * it / 81.0 }
        for (band in 0 until 80) {
            var energy = 0.0
            for (k in power.indices) {
                val hz = k * 16000.0 / 512
                val rising = (mel(hz) - edges[band]) / (edges[band + 1] - edges[band])
                val falling = (edges[band + 2] - mel(hz)) / (edges[band + 2] - edges[band + 1])
                energy += power[k] * minOf(rising, falling).coerceAtLeast(0.0)
            }
            assertEquals("band $band", ln(energy), actual[band].toDouble(), .001)
        }
    }

    @Test fun sevenFramesStackAroundEverySixthFrameWithReplicationThenPositionSpecificCmvn() {
        val pcm = ShortArray(400 + 6 * 160) { (it * it % 20_000).toShort() }
        val normalized = SenseVoiceFeatures(metadata + mapOf(
            "neg_mean" to (0 until 560).joinToString(",") { (-it).toString() },
            "inv_stddev" to vector("0.5"),
        )).extract(pcm)
        assertEquals(2 * 560, normalized.size)
        val windows = listOf(listOf(0, 0, 0, 0, 1, 2, 3), listOf(3, 4, 5, 6, 6, 6, 6))
        for ((row, window) in windows.withIndex()) for ((slot, frame) in window.withIndex()) {
            val base = frame * 160
            val reference = frontend.extract(pcm.copyOfRange(base, base + 400))
            for (band in 0 until 80) {
                val column = slot * 80 + band
                assertEquals((reference[band] - column) / 2, normalized[row * 560 + column], .0001f)
            }
        }
    }

    @Test fun boundedLongClipCanBeCancelledDuringFeatureExtraction() {
        val pcm = ShortArray(16 * 16_000)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            frontend.extract(pcm) { if (++checks == 2) throw CancellationException() }
        }
        assertEquals(2, checks)
        assertEquals(267 * 560, frontend.extract(pcm).size)
    }

    @Test fun incompatibleModelMetadataFailsBeforeProcessingAudio() {
        for (bad in listOf("normalize_samples" to "1", "lfr_window_size" to "5", "lfr_window_shift" to "1",
            "neg_mean" to "1", "neg_mean" to vector("NaN"), "inv_stddev" to vector("0"))) {
            assertThrows(IllegalArgumentException::class.java) { SenseVoiceFeatures(metadata + bad) }
        }
    }
}
