package io.pocketfbt.translation

import org.junit.Assert.*
import org.junit.Test

class MicGateTest {
    private class FakeSource : AudioSource {
        var opens = 0
        var closes = 0
        var reads = 0
        var frame: ShortArray? = null
        var duringRead: (() -> Unit)? = null
        var hardwareTime: ((Long) -> CaptureTime?)? = null

        override fun captureTime(readStartedMs: Long): CaptureTime? {
            val clock = hardwareTime ?: return super.captureTime(readStartedMs)
            return clock(readStartedMs)
        }

        override fun open() { check(opens == closes); opens++ }
        override fun close() { check(opens == closes + 1); closes++ }

        override fun read(): ShortArray? {
            check(opens == closes + 1)
            reads++
            val result = frame?.copyOf()
            val action = duringRead
            duringRead = null
            action?.invoke()
            return result
        }
    }

    private class Rig(mode: MicGate.Mode = MicGate.Mode.CHANGES_ONLY, cancelOnMute: Boolean = false) {
        var ms = 0L
        val source = FakeSource()
        val seen = mutableListOf<Int>()
        val segments = mutableListOf<AudioSegment>()
        val cancelled = mutableListOf<Long>()
        val gate = MicGate(source, { ms }, { frame ->
            seen.add(frame[0].toInt())
            if (frame[0].toInt() == 0) Vad.SILENCE else Vad.SPEECH
        }, { segments.add(it) }, { cancelled.add(it) }, mode, cancelOnMute)

        fun syncAndOpen() {
            gate.signal(MicSignal.MUTED)
            gate.signal(MicSignal.OPEN)
        }

        fun read(count: Int, marker: Int) {
            source.frame = ShortArray(320) { marker.toShort() }
            repeat(count) { gate.read(); ms += 20 }
        }
    }

    @Test fun deliveryRechecksTheGenerationAfterNormalMuteAndTimeout() = Rig().run {
        gate.start()
        val generation = gate.generation
        assertFalse(gate.deliver(generation) { error("Unsynced") })
        syncAndOpen()
        assertTrue(gate.deliver(generation) { true })
        gate.signal(MicSignal.MUTED)
        assertTrue(gate.deliver(generation) { true })
        gate.signal(MicSignal.OPEN)
        ms += 12_000
        assertFalse(gate.deliver(generation) { error("Expired") })
        assertEquals(MicGate.State.WAITING_FOR_MUTE, gate.state)
        syncAndOpen()
        assertFalse(gate.deliver(generation) { error("Old generation") })
        assertTrue(gate.deliver(gate.generation) { true })
        gate.signal(MicSignal.AVATAR_CHANGED)
        assertFalse(gate.deliver(gate.generation) { error("Must resync") })
    }

    @Test fun onlyTheUserStartsCaptureAndOnlySyncedTurnsReachVad() = Rig().run {
        syncAndOpen()
        read(1, 99)
        assertEquals(0, source.opens)
        gate.start()
        gate.start()
        read(4, 99)
        gate.signal(MicSignal.OPEN)
        read(3, 99)
        assertEquals(MicGate.State.WAITING_FOR_MUTE, gate.state)
        gate.signal(MicSignal.MUTED)
        read(4, 99)
        assertEquals(11, source.reads)
        assertTrue(seen.isEmpty())

        val firstMs = ms
        gate.signal(MicSignal.OPEN)
        read(2, 1)
        gate.signal(MicSignal.OPEN)
        read(2, 2)
        gate.signal(MicSignal.MUTED)
        gate.signal(MicSignal.MUTED)
        val first = segments.single()
        assertEquals(firstMs, first.startMs)
        assertEquals(ms, first.endMs)
        assertEquals(4 * 320, first.pcm.size)
        assertEquals(AudioSegment.End.MUTED, first.reason)
        read(5, 99)
        gate.signal(MicSignal.OPEN)
        read(3, 3)
        gate.signal(MicSignal.MUTED)
        assertEquals(listOf(1, 1, 2, 2, 3, 3, 3), seen)
        assertEquals(2, segments.size)
        assertEquals(first.turnId + 1, segments.last().turnId)
        assertEquals(first.generation, segments.last().generation)
        assertEquals(1, source.opens)
        assertEquals(0, source.closes)
        assertTrue(cancelled.isEmpty())

        gate.stop()
        gate.stop()
        syncAndOpen()
        read(2, 99)
        assertEquals(23, source.reads)
        assertEquals(1, source.closes)
        assertEquals(listOf(first.generation), cancelled)
        assertEquals(MicGate.State.STOPPED, gate.state)
    }

    @Test fun entireReadIsDroppedAcrossOpenMuteReopenAndResync() = Rig().run {
        gate.start()
        gate.signal(MicSignal.MUTED)
        source.duringRead = { gate.signal(MicSignal.OPEN) }
        read(1, 99)
        read(3, 1)
        source.duringRead = { syncAndOpen() }
        read(1, 99)
        assertEquals(20L, segments.single().startMs)
        assertEquals(80L, segments.single().endMs)

        val oldGeneration = gate.generation
        read(3, 2)
        source.duringRead = { gate.invalidate(); syncAndOpen() }
        read(1, 99)
        read(3, 3)
        source.duringRead = { gate.signal(MicSignal.MUTED) }
        read(1, 99)
        assertEquals(listOf(1, 1, 1, 2, 2, 2, 3, 3, 3), seen)
        assertEquals(listOf(oldGeneration), cancelled)
        assertEquals(listOf(1, 3), segments.map { it.pcm.first().toInt() })
        assertTrue(segments.last().pcm.all { it.toInt() == 3 })
        assertEquals(gate.generation, segments.last().generation)
        assertEquals(1, source.opens)
    }

    @Test fun bufferedOrUntimedFramesNeverReachVadAfterOpen() = Rig().run {
        gate.start()
        gate.signal(MicSignal.MUTED)
        ms = 1000
        gate.signal(MicSignal.OPEN, receivedMs = 1000)
        source.hardwareTime = { CaptureTime(995, 1015) }
        read(1, 99)
        source.hardwareTime = { null }
        read(1, 99)
        source.hardwareTime = { CaptureTime(it - 30, it - 10) }
        read(3, 1)
        gate.signal(MicSignal.MUTED)
        assertEquals(listOf(1, 1, 1), seen)
        assertEquals(1010L, segments.single().startMs)
    }

    @Test fun receiverTimeCannotReopenNewerMute() = Rig().run {
        gate.start()
        ms = 100
        gate.signal(MicSignal.MUTED, receivedMs = 100)
        ms = 140
        gate.signal(MicSignal.OPEN, receivedMs = 99)
        assertEquals(MicGate.State.MUTED, gate.state)
        gate.signal(MicSignal.OPEN, receivedMs = 141)
        assertEquals(MicGate.State.MUTED, gate.state)
        gate.signal(MicSignal.OPEN, receivedMs = 139)
        assertEquals(MicGate.State.OPEN, gate.state)
    }

    @Test fun avatarChangeCancelsAndStaleSignalsCannotResyncOrReopen() = Rig().run {
        gate.start()
        syncAndOpen()
        val old = gate.generation
        read(4, 1)
        gate.signal(MicSignal.AVATAR_CHANGED)
        gate.signal(MicSignal.MUTED, old)
        gate.signal(MicSignal.OPEN)
        read(5, 99)
        assertEquals(MicGate.State.WAITING_FOR_MUTE, gate.state)
        gate.signal(MicSignal.MUTED)
        gate.signal(MicSignal.OPEN, old)
        read(2, 99)
        assertEquals(MicGate.State.MUTED, gate.state)
        assertEquals(listOf(old), cancelled)
        assertTrue(segments.isEmpty())
        assertEquals(4, seen.size)
        assertEquals(1, source.opens)
        assertEquals(0, source.closes)
    }

    @Test fun duplicateOpenCannotExtendChangesOnlyDeadlineAndReadMayStraddleExpiry() = Rig().run {
        gate.start()
        syncAndOpen()
        val old = gate.generation
        read(3, 1)
        ms = 11_980
        gate.signal(MicSignal.OPEN)
        source.duringRead = { ms = 12_000 }
        read(1, 99)
        gate.signal(MicSignal.OPEN)
        read(2, 99)
        assertEquals(MicGate.State.WAITING_FOR_MUTE, gate.state)
        assertEquals(listOf(old), cancelled)
        assertEquals(3, seen.size)
        assertTrue(segments.isEmpty())
        syncAndOpen()
        read(3, 2)
        gate.signal(MicSignal.MUTED)
        assertTrue(segments.single().pcm.all { it.toInt() == 2 })
        assertEquals(1, source.opens)
    }

    @Test fun verifiedStatusUsesObservationTimeNotDeliveryAndLateRepliesLoseToMute() =
        Rig(MicGate.Mode.VERIFIED).run {
            gate.start()
            val old = gate.generation
            gate.signal(MicSignal.MUTED, old, observedMs = ms)
            gate.signal(MicSignal.OPEN)
            read(4, 1)
            ms = 1_100
            gate.signal(MicSignal.OPEN, old, observedMs = 1_000)
            ms = 3_499
            gate.tick()
            assertEquals(MicGate.State.OPEN, gate.state)
            ms++
            gate.tick()
            assertEquals(listOf(old), cancelled)
            assertTrue(segments.isEmpty())
            syncAndOpen()
            read(3, 2)
            val request = ms
            ms++
            gate.signal(MicSignal.MUTED)
            ms++
            gate.signal(MicSignal.OPEN, gate.generation, request)
            gate.signal(MicSignal.OPEN, gate.generation, request + 1)
            assertEquals(MicGate.State.MUTED, gate.state)
            assertEquals(1, segments.size)
        }

    @Test fun optionalCancelOnMuteDiscardsTailAndRevokesCompletedWorkOnlyOnce() = Rig(cancelOnMute = true).run {
        gate.start()
        syncAndOpen()
        read(6, 1)
        read(28, 0)
        read(6, 2)
        gate.signal(MicSignal.MUTED)
        gate.signal(MicSignal.MUTED)
        assertEquals(listOf(segments.single().generation), cancelled)
        gate.signal(MicSignal.OPEN)
        assertEquals(MicGate.State.OPEN, gate.state)
        read(4, 3)
        val current = gate.generation
        gate.stop()
        assertEquals(current, cancelled.last())
        assertEquals(1, segments.size)
    }

    @Test fun stoppedSessionCannotDeliverIntoRestartedCapture() = Rig().run {
        gate.start()
        syncAndOpen()
        val old = gate.generation
        read(3, 1)
        source.duringRead = { gate.stop(); gate.start(); syncAndOpen() }
        read(1, 99)
        gate.signal(MicSignal.MUTED, old)
        read(3, 2)
        gate.signal(MicSignal.MUTED)
        assertEquals(listOf(1, 1, 1, 2, 2, 2), seen)
        assertTrue(segments.single().pcm.all { it.toInt() == 2 })
        assertEquals(listOf(old), cancelled)
        assertEquals(2, source.opens)
        assertEquals(1, source.closes)
    }

    @Test fun lostMalformedOrDeniedCaptureStopsInsteadOfFlushing() {
        for (bad in listOf(null, ShortArray(319), ShortArray(321))) Rig().run {
            gate.start()
            syncAndOpen()
            read(3, 1)
            source.frame = bad
            gate.read()
            assertEquals(MicGate.State.STOPPED, gate.state)
            assertEquals(1, source.closes)
            assertEquals(1, cancelled.size)
            assertTrue(segments.isEmpty())
            assertEquals(3, seen.size)
        }
        Rig().run {
            gate.start()
            source.duringRead = { throw SecurityException() }
            assertThrows(SecurityException::class.java) { gate.read() }
            assertEquals(MicGate.State.STOPPED, gate.state)
            assertEquals(1, source.closes)
        }
    }
}
