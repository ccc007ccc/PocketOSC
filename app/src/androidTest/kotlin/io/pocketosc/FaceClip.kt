package io.pocketosc

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.File

/** Isolated test only. Decode VP9 in order because WebM time seeks can return the same sync frame. */
internal object FaceClip {
    private const val START_US = 62_000_000L

    fun decode(clip: File, frame: (Bitmap, Long) -> Unit): Int {
        val stream = MediaExtractor()
        try {
            stream.setDataSource(clip.path)
            val track = (0 until stream.trackCount).first {
                stream.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_VP9
            }
            stream.selectTrack(track)
            stream.seekTo(START_US, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val format = stream.getTrackFormat(track)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_VP9)
            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
                return read(stream, decoder, frame)
            } finally {
                decoder.release()
            }
        } finally {
            stream.release()
        }
    }

    private fun read(stream: MediaExtractor, decoder: MediaCodec, frame: (Bitmap, Long) -> Unit): Int {
        val deadline = SystemClock.elapsedRealtime() + 180_000L
        val info = MediaCodec.BufferInfo()
        val pixels = IntArray(960 * 540)
        val hashes = mutableSetOf<Int>()
        var n = 0
        var last = 0L
        while (n < 239) {
            check(SystemClock.elapsedRealtime() < deadline) { "Video decoder stalled at $n" }
            val input = decoder.dequeueInputBuffer(1_000)
            if (input >= 0) {
                val size = stream.readSampleData(checkNotNull(decoder.getInputBuffer(input)), 0)
                check(size > 0) { "Unexpected end of video at $n" }
                decoder.queueInputBuffer(input, 0, size, stream.sampleTime, 0)
                stream.advance()
            }
            val output = decoder.dequeueOutputBuffer(info, 10_000)
            if (output < 0) continue
            val time = info.presentationTimeUs
            try {
                if (info.size == 0 || time < START_US) continue
                check(if (n == 0) time - START_US < 34_000 else time - last in 32_000..35_000)
                last = time
                if (n++ % 2 != 0) continue
                checkNotNull(decoder.getOutputImage(output)).use { image -> downsample(image, pixels) }
            } finally {
                decoder.releaseOutputBuffer(output, false)
            }
            hashes.add(pixels.contentHashCode())
            val bitmap = Bitmap.createBitmap(pixels, 960, 540, Bitmap.Config.ARGB_8888)
            try {
                frame(bitmap, time * 1000)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
        return hashes.size
    }

    // One RGB pixel per 2x2 luma block. Android decoders may use padded or interleaved chroma.
    private fun downsample(image: Image, result: IntArray) {
        check(image.format == ImageFormat.YUV_420_888)
        val crop = image.cropRect
        check(crop.width() == 1920 && crop.height() == 1080)
        val (yy, uu, vv) = image.planes
        check(yy.pixelStride == 1)
        val luma = yy.buffer
        val u = uu.buffer
        val v = vv.buffer
        val yStride = yy.rowStride
        val uStep = uu.pixelStride
        val vStep = vv.pixelStride
        var index = 0
        for (row in 0 until 540) {
            val yRow = crop.top + row * 2
            val yBase = luma.position() + yRow * yStride + crop.left
            val uBase = u.position() + yRow / 2 * uu.rowStride + crop.left / 2 * uStep
            val vBase = v.position() + yRow / 2 * vv.rowStride + crop.left / 2 * vStep
            for (col in 0 until 960) {
                val i = yBase + col * 2
                val sum = (luma.get(i).toInt() and 255) + (luma.get(i + 1).toInt() and 255) +
                    (luma.get(i + yStride).toInt() and 255) + (luma.get(i + yStride + 1).toInt() and 255)
                val y = 298 * ((sum + 2) / 4 - 16) + 128
                val cb = (u.get(uBase + col * uStep).toInt() and 255) - 128
                val cr = (v.get(vBase + col * vStep).toInt() and 255) - 128
                val red = ((y + 409 * cr) shr 8).coerceIn(0, 255)
                val green = ((y - 100 * cb - 208 * cr) shr 8).coerceIn(0, 255)
                val blue = ((y + 516 * cb) shr 8).coerceIn(0, 255)
                result[index++] = (255 shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
    }
}
