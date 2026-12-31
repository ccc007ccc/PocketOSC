package io.pocketosc.web

import io.pocketosc.translation.CaptureTime
import io.pocketosc.translation.AudioSegment
import io.pocketosc.translation.GameMic
import io.pocketosc.translation.MicGate
import io.pocketosc.translation.Vad
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class BrowserAudioTest {
    private var clock = 1000L
    private val audio = BrowserAudio { clock }

    @Test fun remoteSpeechRequiresMatchingWindowAndConfirmationAfterArrival() {
        val remote = BrowserAudio(true) { clock }
        val heard = mutableListOf<Int>()
        val tails = mutableListOf<AudioSegment>()
        val cancelled = mutableListOf<Long>()
        val gate = MicGate(remote, { clock }, { heard += it[0].toInt(); Vad.SPEECH },
            tails::add, {}, cancelled::add)
        var seq = 0
        fun batch(value: Int, window: Long, delay: Long = 80) {
            clock += delay
            val bytes = ByteBuffer.allocate(4 * 640).order(ByteOrder.LITTLE_ENDIAN)
            repeat(1280) { bytes.putShort(value.toShort()) }
            assertTrue(remote.accept(seq, bytes.array(), window))
            seq += 4
            repeat(4) { assertTrue(gate.read()) }
        }
        gate.start(true)
        assertFalse(remote.accept(0, ByteArray(640)))
        assertEquals(0L, gate.openWindow())
        batch(10, 0)
        gate.observe(true, clock)
        batch(20, 0)
        gate.observe(false, clock)
        val first = gate.openWindow()
        assertTrue(first > 0)
        batch(30, 0)
        batch(40, first, 160)
        gate.observe(false, clock - 1)
        assertTrue(heard.isEmpty())
        clock++
        gate.observe(false, clock)
        assertEquals(List(4) { 40 }, heard)
        batch(40, first, 0) // next packet was queued behind the delayed one
        clock++
        gate.observe(false, clock)
        batch(50, first, 78) // not yet confirmed at mute
        gate.observe(true, clock)
        assertEquals(GameMic.MUTED, gate.gameMic)
        assertEquals(0L, gate.openWindow())
        val tail = tails.single()
        assertEquals(AudioSegment.End.MUTED, tail.reason)
        assertEquals(setOf(40), tail.pcm.map(Short::toInt).toSet())
        assertTrue(gate.deliver(tail.generation) { true })
        assertTrue(cancelled.isEmpty())
        gate.observe(false, clock)
        val second = gate.openWindow()
        assertTrue(second > first)
        batch(60, first, 220)
        repeat(4) { batch(70, first) }
        batch(80, second)
        clock++
        gate.observe(false, clock)
        assertEquals(List(8) { 40 } + List(4) { 80 }, heard)
        batch(90, second)
        gate.observe(null, clock)
        assertEquals(GameMic.WAITING, gate.gameMic)
        assertEquals(listOf(tail.generation), cancelled)
        assertEquals(0L, gate.openWindow())
        gate.observe(false, clock)
        assertTrue(gate.openWindow() > second)
        clock += 801
        assertEquals(0L, gate.openWindow())
        assertFalse(gate.deliver(tail.generation + 1) { error("Expired caption") })
        assertEquals(12, heard.size)
        gate.stop()
        remote.close()
    }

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
