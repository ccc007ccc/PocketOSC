package io.pocketosc.pose

import io.pocketosc.core.Joint
import io.pocketosc.core.Landmark
import io.pocketosc.core.Observation
import io.pocketosc.core.Vec3
import java.io.ByteArrayInputStream
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PoseBenchmarkTest {
    private fun pose(time: Long, visible: Boolean) = Observation(time, 720, 1280, 1200.0,
        mapOf(Joint.LEFT_HIP to Landmark(.4, .5, Vec3.ZERO, if (visible) .8 else .1),
            Joint.RIGHT_HIP to Landmark(1.1, .5, Vec3.ZERO, .9)))

    @Test fun measuresSingleLoadAndFourEstimatesOnly() = runBlocking {
        val progress = mutableListOf<Int>()
        val frames = mutableListOf<Int>()
        val stamps = mutableListOf<Long>()
        var clock = 0L
        var loads = 0
        var closes = 0
        val result = runPoseRounds(
            open = { loads++; clock += 100_000_000L; AutoCloseable { closes++ } },
            copy = { clock += 7_000_000L; progress.last() },
            recycle = { frames += it; clock += 4_000_000L },
            estimate = { _, frame, time ->
                stamps += time
                clock += listOf(15L, 11L, 14L, 9L)[frame - 1] * 1_000_000L
                pose(time, frame == 4)
            },
            progress = { progress += it; clock += 10_000_000L },
            nowNs = { clock },
        )
        assertEquals(1, loads)
        assertEquals(1, closes)
        assertEquals(listOf(1, 2, 3, 4), progress)
        assertEquals(progress, frames)
        assertEquals((1L..4L).map { it * 1_000_000_000L / 30 }, stamps)
        assertEquals(listOf(115L, 11L, 14L, 9L), result.timing.roundsMs)
        assertEquals(11L, result.timing.repeatMedianMs)
        assertEquals(1, result.joints)
        assertEquals(720 to 1280, result.width to result.height)
    }

    @Test fun missingPoseDoesNotReuseJointsFromEarlierRounds() = runBlocking {
        var frame = 0
        val result = runPoseRounds({ AutoCloseable {} }, { ++frame }, {},
            { _, index, time -> pose(time, index < 4) }, {})
        assertEquals(0, result.joints)
    }

    @Test fun cancellationDuringLoadClosesBothModelAndFrameBeforeInference() = runBlocking {
        var recycled = 0
        var closed = 0
        val job = launch {
            runPoseRounds(
                open = { cancel(); AutoCloseable { closed++ } },
                copy = { Unit }, recycle = { recycled++ },
                estimate = { _, _, _ -> error("unexpected inference") }, progress = {},
            )
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, recycled)
        assertEquals(1, closed)
    }

    @Test fun failuresReleaseEveryAcquiredResource() {
        for (failAtOpen in listOf(true, false)) {
            var closed = 0
            var recycled = 0
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    runPoseRounds(open = {
                        if (failAtOpen) error("load")
                        AutoCloseable { closed++ }
                    }, copy = { Unit }, recycle = { recycled++ },
                        estimate = { _, _, _ -> error("estimate") }, progress = {})
                }
            }
            assertEquals(1, recycled)
            assertEquals(if (failAtOpen) 0 else 1, closed)
        }
    }

    @Test fun downscalesWithoutCroppingOrUpscalingAndRejectsExtremeInput() {
        assertEquals(720 to 1280, poseImageSize(2160, 3840))
        assertEquals(1280 to 960, poseImageSize(8192, 6144))
        assertEquals(400 to 600, poseImageSize(400, 600))
        for ((w, h) in listOf(0 to 800, 80 to 9000, 12000 to 8000, Int.MAX_VALUE to Int.MAX_VALUE)) {
            assertThrows(PoseBenchmarkImageException::class.java) { poseImageSize(w, h) }
        }
    }

    @Test fun boundedStreamHandlesPipesAndUntrustedSizes() {
        val bytes = ByteArray(1024) { it.toByte() }
        fun read(data: ByteArray, length: Long) = runBlocking {
            val buffer = readPoseImage(ByteArrayInputStream(data), length, bytes.size)
            ByteArray(buffer.remaining()).also { buffer.get(it) }
        }
        for (length in listOf(-1L, 5L, 1024L)) {
            assertArrayEquals(bytes, read(bytes, length))
            assertThrows(PoseBenchmarkImageException::class.java) { read(bytes + 1.toByte(), length) }
        }
        assertThrows(PoseBenchmarkImageException::class.java) { read(byteArrayOf(), -1L) }
        assertThrows(PoseBenchmarkImageException::class.java) { read(bytes, Long.MAX_VALUE) }
    }
}
