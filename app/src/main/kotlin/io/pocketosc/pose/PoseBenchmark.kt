package io.pocketosc.pose

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import io.pocketosc.core.Observation
import io.pocketosc.translation.BenchmarkTimings
import io.pocketosc.translation.OFFLINE_BENCHMARK_ROUNDS
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Only the last frame's visible joint count leaves this test. Zero means no usable pose. */
internal data class PoseBenchmarkResult(
    val timing: BenchmarkTimings,
    val joints: Int,
    val width: Int,
    val height: Int,
)

/** Content providers can put the original URI in their exception messages. */
internal class PoseBenchmarkImageException : IOException()

/** The caller holds the benchmark session and excludes camera use. Keep the estimator,
 * including its component lease, on one private analyzer thread for its entire lifetime. */
internal suspend fun benchmarkPose(
    context: Context, model: PoseModels, image: Uri, progress: (Int) -> Unit,
): PoseBenchmarkResult = runBenchmark(context, model, progress) { decodePhoto(context.contentResolver, image) }

internal suspend fun benchmarkPose(
    context: Context, model: PoseModels, jpeg: ByteArray, progress: (Int) -> Unit,
): PoseBenchmarkResult = runBenchmark(context, model, progress) {
    if (jpeg.size < 3 || jpeg[0] != 0xff.toByte() || jpeg[1] != 0xd8.toByte() || jpeg[2] != 0xff.toByte())
        throw PoseBenchmarkImageException()
    decodeImage(ByteBuffer.wrap(jpeg))
}

private suspend fun runBenchmark(
    context: Context, model: PoseModels, progress: (Int) -> Unit, load: suspend () -> Bitmap,
): PoseBenchmarkResult = Executors.newSingleThreadExecutor { Thread(it, "PocketOSC-pose-test") }
    .asCoroutineDispatcher().use { worker ->
        withContext(worker) {
            val photo = load()
            try {
                // Match FrameAnalyzer's fallback when no camera intrinsics are available.
                val focal = 1.05 * Math.hypot(photo.width.toDouble(), photo.height.toDouble())
                runPoseRounds(
                    open = { model.open(context.applicationContext) },
                    // MediaPipe may recycle its input. Never hand it the original bitmap.
                    copy = { photo.copy(Bitmap.Config.ARGB_8888, false) ?: throw PoseBenchmarkImageException() },
                    recycle = { if (!it.isRecycled) it.recycle() },
                    estimate = { estimator, frame, time -> estimator.estimate(frame, time, focal) },
                    progress = { round -> withContext(Dispatchers.Main.immediate) { progress(round) } },
                )
            } finally {
                photo.recycle()
            }
        }
    }

/** Replay one frame at 30 Hz in model time so both VIDEO mode and Fit1's detector
 * cache get camera-like timestamps even on a slow first load. No real-time waits. */
internal suspend fun <Model : AutoCloseable, Frame> runPoseRounds(
    open: () -> Model,
    copy: () -> Frame,
    recycle: (Frame) -> Unit,
    estimate: (Model, Frame, Long) -> Observation,
    progress: suspend (Int) -> Unit,
    nowNs: () -> Long = System::nanoTime,
): PoseBenchmarkResult {
    val times = ArrayList<Long>(OFFLINE_BENCHMARK_ROUNDS)
    var model: Model? = null
    var last: Observation? = null
    try {
        for (round in 1..OFFLINE_BENCHMARK_ROUNDS) {
            currentCoroutineContext().ensureActive()
            progress(round)
            currentCoroutineContext().ensureActive()
            val frame = copy()
            try {
                val start = nowNs()
                val estimator = model ?: open().also { model = it }
                currentCoroutineContext().ensureActive()
                last = estimate(estimator, frame, round * 1_000_000_000L / 30)
                times += ((nowNs() - start) / 1_000_000.0).roundToLong()
            } finally {
                recycle(frame)
            }
        }
        currentCoroutineContext().ensureActive()
        val pose = checkNotNull(last)
        return PoseBenchmarkResult(BenchmarkTimings(times), pose.joints().values.count { it.visible() },
            pose.width(), pose.height())
    } finally {
        model?.close()
    }
}

private suspend fun decodePhoto(resolver: ContentResolver, image: Uri): Bitmap = try {
    if (image.scheme != ContentResolver.SCHEME_CONTENT || image.authority.isNullOrBlank())
        throw PoseBenchmarkImageException()
    val bytes = resolver.openAssetFileDescriptor(image, "r")?.use { file ->
        file.createInputStream().use { readPoseImage(it, file.length) }
    } ?: throw PoseBenchmarkImageException()
    currentCoroutineContext().ensureActive()
    decodeImage(bytes)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    throw PoseBenchmarkImageException()
}

// ImageDecoder applies all EXIF rotations and reflections, including transposed images.
private fun decodeImage(bytes: ByteBuffer): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, info, _ ->
        if (info.isAnimated) throw PoseBenchmarkImageException()
        val (width, height) = poseImageSize(info.size.width, info.size.height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        decoder.setTargetSize(width, height)
    }

/** Match the camera's 1280-pixel long edge, keeping the entire frame and its aspect ratio.
 * Bound the encoded dimensions too, since some formats require full-resolution scratch space. */
internal fun poseImageSize(width: Int, height: Int): Pair<Int, Int> {
    val longest = maxOf(width, height)
    if (minOf(width, height) < 32 || longest > 16_384 || width.toLong() * height > 64_000_000L)
        throw PoseBenchmarkImageException()
    val scale = minOf(1.0, 1280.0 / longest)
    val w = (width * scale).roundToInt()
    val h = (height * scale).roundToInt()
    if (minOf(w, h) < 32) throw PoseBenchmarkImageException()
    return w to h
}

/** Some document providers return a pipe with unknown length. Bound the actual read too. */
internal suspend fun readPoseImage(input: InputStream, length: Long, limit: Int = 24 * 1024 * 1024): ByteBuffer {
    if (length > limit) throw PoseBenchmarkImageException()
    var data = ByteArray(if (length > 0) length.toInt() else minOf(64 * 1024, limit))
    var used = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        if (used == data.size) {
            val next = input.read()
            if (next < 0) break
            if (used == limit) throw PoseBenchmarkImageException()
            data = data.copyOf(minOf(limit, used * 2))
            data[used++] = next.toByte()
        } else {
            val read = input.read(data, used, minOf(data.size - used, 64 * 1024))
            if (read < 0) break
            if (read == 0) throw PoseBenchmarkImageException()
            used += read
        }
    }
    if (used == 0) throw PoseBenchmarkImageException()
    return ByteBuffer.wrap(data, 0, used)
}
