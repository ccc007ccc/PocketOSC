package io.pocketosc.translation

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

/**
 * SenseVoiceSmall's 16 kHz Kaldi front end. The ONNX graph expects the original
 * signed PCM scale, 80 log-mel bands and a seven-frame stack sampled every 60 ms.
 * Scratch arrays belong to one utterance. No audio is retained by the session.
 */
internal class SenseVoiceFeatures(metadata: Map<String, String>) {
    private val offset = normalization(metadata, "neg_mean")
    private val scale = normalization(metadata, "inv_stddev")

    init {
        require(metadata["normalize_samples"] == "0")
        require(metadata["lfr_window_size"] == WINDOW.toString() && metadata["lfr_window_shift"] == STRIDE.toString())
        require(scale.all { it > 0f })
    }

    private fun normalization(metadata: Map<String, String>, name: String): FloatArray {
        val values = metadata.getValue(name).split(',')
        require(values.size == WIDTH)
        return FloatArray(WIDTH) { values[it].toFloat().also { value -> require(value.isFinite()) } }
    }

    fun extract(pcm: ShortArray, checkActive: () -> Unit = {}): FloatArray {
        require(pcm.size in FRAME..16 * RATE)
        val count = (pcm.size - FRAME) / HOP + 1
        val bands = FloatArray(count * BANDS)
        val real = FloatArray(FFT)
        val imag = FloatArray(FFT)
        for (frame in 0 until count) {
            if (frame % 16 == 0) checkActive()
            spectrum(pcm, frame * HOP, real, imag)
            for (band in filters.indices) {
                val filter = filters[band]
                var energy = 0f
                for (i in filter.weights.indices) energy += real[filter.first + i] * filter.weights[i]
                bands[frame * BANDS + band] = ln(maxOf(energy, EPSILON))
            }
        }

        // Duplicate boundary frames before applying the positional CMVN values.
        val rows = (count + STRIDE - 1) / STRIDE
        val features = FloatArray(rows * WIDTH)
        for (row in 0 until rows) {
            for (slot in 0 until WINDOW) {
                val index = (row * STRIDE + slot - WINDOW / 2).coerceIn(0, count - 1)
                for (band in 0 until BANDS) {
                    val column = slot * BANDS + band
                    features[row * WIDTH + column] = (bands[index * BANDS + band] + offset[column]) * scale[column]
                }
            }
        }
        return features
    }

    private fun spectrum(pcm: ShortArray, start: Int, real: FloatArray, imag: FloatArray) {
        var sum = 0
        for (i in 0 until FRAME) sum += pcm[start + i]
        val mean = sum.toFloat() / FRAME
        var previous = pcm[start] - mean
        // Pre-emphasis and symmetric Hamming, directly in the FFT input order.
        for (i in 0 until FRAME) {
            val sample = pcm[start + i] - mean
            real[reversed[i]] = (sample - 0.97f * previous) * hamming[i]
            previous = sample
        }
        for (i in FRAME until FFT) real[reversed[i]] = 0f
        imag.fill(0f)
        var half = 1
        while (half < FFT) {
            val step = FFT / (2 * half)
            for (base in 0 until FFT step 2 * half) {
                var phase = 0
                for (a in base until base + half) {
                    val b = a + half
                    val x = real[b] * cosine[phase] - imag[b] * sine[phase]
                    val y = real[b] * sine[phase] + imag[b] * cosine[phase]
                    real[b] = real[a] - x
                    imag[b] = imag[a] - y
                    real[a] += x
                    imag[a] += y
                    phase += step
                }
            }
            half *= 2
        }
        for (i in 0 until FFT / 2) real[i] = real[i] * real[i] + imag[i] * imag[i]
    }

    private class Filter(val first: Int, val weights: FloatArray)

    companion object {
        private const val RATE = 16_000
        private const val FRAME = 400
        private const val HOP = 160
        private const val FFT = 512
        private const val BANDS = 80
        private const val WINDOW = 7
        private const val STRIDE = 6
        private const val EPSILON = 1.1920929e-7f
        const val WIDTH = BANDS * WINDOW

        private val reversed = IntArray(FFT) { Integer.reverse(it) ushr Integer.numberOfLeadingZeros(FFT - 1) }
        private val hamming = FloatArray(FRAME) { (0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1))).toFloat() }
        private val cosine = FloatArray(FFT / 2) { cos(-2 * PI * it / FFT).toFloat() }
        private val sine = FloatArray(FFT / 2) { sin(-2 * PI * it / FFT).toFloat() }

        // At most two triangular filters overlap at a given frequency. Store
        // only the contiguous nonzero weights instead of multiplying 80 × 256.
        private fun mel(hz: Double) = 1127.0 * ln(1.0 + hz / 700.0)
        private val filters = Array(BANDS) { band ->
            val low = mel(20.0)
            val step = (mel(RATE / 2.0) - low) / (BANDS + 1)
            val center = low + step * (band + 1)
            val weights = FloatArray(FFT / 2) {
                maxOf(0.0, 1.0 - abs(mel(it * RATE.toDouble() / FFT) - center) / step).toFloat()
            }
            val first = weights.indexOfFirst { it > 0f }
            Filter(first, weights.copyOfRange(first, weights.indexOfLast { it > 0f } + 1))
        }
    }
}
