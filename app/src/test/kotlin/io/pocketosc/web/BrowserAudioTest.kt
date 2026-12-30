package io.pocketosc.web

import io.pocketosc.translation.CaptureTime
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class BrowserAudioTest {
    private var clock = 1000L
    private val audio = BrowserAudio { clock }

    @Test fun drainsOnlyAcknowledgedPcm16LittleEndianFramesBeforeCleanEnd() {
        val data = ByteBuffer.allocate(1280).order(ByteOrder.LITTLE_ENDIAN)
        repeat(320) { data.putShort((-2345).toShort()) }
        repeat(320) { data.putShort(32767) }
        clock += 40
        assertTrue(audio.accept(0, data.array()))
        data.array().fill(0)
        assertFalse(audio.finish(1))
        assertTrue(audio.finish(2))
        assertFalse(audio.accept(2, ByteArray(640)))
        assertArrayEquals(ShortArray(320) { -2345 }, audio.read())
        assertEquals(CaptureTime(1000, 1020), audio.captureTime(clock))
        assertArrayEquals(ShortArray(320) { 32767 }, audio.read())
        assertFalse(audio.endOfInput())
        assertNull(audio.read())
        assertTrue(audio.endOfInput())
        audio.close()
    }

    @Test fun rejectsMalformedOutOfOrderAndReplayedFrames() {
        for (bytes in listOf(0, 1, 639, 641, 6400)) assertFalse(audio.accept(0, ByteArray(bytes)))
        assertFalse(audio.accept(1, ByteArray(640)))
        assertTrue(audio.accept(0, ByteArray(640)))
        assertFalse(audio.accept(0, ByteArray(640)))
        assertFalse(audio.accept(2, ByteArray(640)))
        clock += 2000
        assertFalse(audio.accept(1, ByteArray(640)))
        assertNull(audio.read())
        assertFalse(audio.endOfInput())
    }

    @Test fun boundedQueueRejectsBacklogAndTimesOut() {
        repeat(10) { batch ->
            clock += 80
            assertTrue(audio.accept(batch * 4, ByteArray(2560)))
        }
        clock += 80
        assertFalse(audio.accept(40, ByteArray(640)))
        audio.discardBufferedAudio(clock)
        assertTrue(audio.accept(40, ByteArray(640)))
        clock += 3500
        assertFalse(audio.alive())
        assertFalse(audio.finish(41))
        audio.close()
        assertNull(audio.read())
        assertFalse(audio.endOfInput())
    }

    @Test fun cancelReleasesBlockedReaderWithoutCompleting() {
        val reading = CompletableFuture.supplyAsync { audio.read() }
        audio.close()
        assertNull(reading.get(1, TimeUnit.SECONDS))
        assertFalse(audio.endOfInput())
        assertFalse(audio.alive())
        assertFalse(audio.accept(0, ByteArray(640)))
    }
}
