package io.pocketosc.translation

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

    private class Rig(mode: MicGate.Mode = MicGate.Mode.CHANGES_ONLY) {
        var ms = 0L
        val source = FakeSource()
        val seen = mutableListOf<Int>()
        val segments = mutableListOf<AudioSegment>()
        val cancelled = mutableListOf<Long>()
        val gate = MicGate(source, { ms }, { frame ->
            seen.add(frame[0].toInt())
            if (frame[0].toInt() == 0) Vad.SILENCE else Vad.SPEECH
        }, { segments.add(it) }, { cancelled.add(it) }, mode, onSpeechSilence = { _, _ -> })

        fun read(count: Int, marker: Int) {
            source.frame = ShortArray(320) { marker.toShort() }
            repeat(count) { gate.read(); ms += 20 }
        }
    }

    @Test fun firstOpenAllowsDeliveryAndOnlyCurrentTailCanSendAfterMute() = Rig().run {
        gate.start()
        val first = gate.generation
        assertFalse(gate.deliver(first) { error("Unknown game state") })
        gate.signal(MicSignal.OPEN, receivedMs = ms)
        assertTrue(gate.deliver(first) { true })
        gate.signal(MicSignal.MUTED)
        assertTrue(gate.deliver(first) { true })
        gate.signal(MicSignal.OPEN)
        assertFalse(gate.deliver(first) { error("Old generation") })
        assertTrue(gate.deliver(gate.generation) { true })
        assertEquals(listOf(first), cancelled)
    }

    @Test fun onlyTheUserStartsCaptureAndOnlyOpenFramesReachVad() = Rig().run {
        gate.signal(MicSignal.OPEN)
        read(1, 99)
        assertEquals(0, source.opens)
        gate.start()
        gate.start()
        assertEquals(MicGate.State.WAITING_FOR_STATUS, gate.state)
        read(4, 99)
        assertTrue(seen.isEmpty())

        val start = ms
        val firstGeneration = gate.generation
        gate.signal(MicSignal.OPEN)
        read(2, 1)
        gate.signal(MicSignal.OPEN)
        read(2, 2)
        read(16, 0)
        val first = segments.single()
        assertEquals(start, first.startMs)
        assertEquals(start + 200, first.endMs)
        assertEquals(10 * 320, first.pcm.size)
        assertEquals(AudioSegment.End.SILENCE, first.reason)
        gate.signal(MicSignal.MUTED)
        gate.signal(MicSignal.MUTED)
        read(5, 99)
        gate.signal(MicSignal.OPEN)
        read(3, 3)
        gate.signal(MicSignal.MUTED)
        assertEquals(listOf(1, 1, 2, 2) + List(16) { 0 } + List(3) { 3 }, seen)
        assertEquals(listOf(AudioSegment.End.SILENCE, AudioSegment.End.MUTED), segments.map { it.reason })
        assertEquals(1, source.opens)
        assertEquals(0, source.closes)
        assertEquals(listOf(firstGeneration), cancelled)

        gate.stop()
        gate.stop()
        gate.signal(MicSignal.OPEN)
        read(2, 99)
        assertEquals(32, source.reads)
        assertEquals(1, source.closes)
        assertEquals(listOf(firstGeneration, firstGeneration + 1), cancelled)
        assertEquals(MicGate.State.STOPPED, gate.state)
    }

    @Test fun entireReadIsDroppedAcrossOpenMuteReopenAndResync() = Rig().run {
        gate.start()
        source.duringRead = { gate.signal(MicSignal.OPEN) }
        read(1, 99)
        val first = gate.generation
        read(3, 1)
        source.duringRead = { gate.signals(listOf(MicSignal.MUTED, MicSignal.OPEN), ms) }
        read(1, 99)
        read(3, 2)
        source.duringRead = { gate.invalidate(); gate.signal(MicSignal.OPEN) }
        read(1, 99)
        read(3, 3)
        read(16, 0)
        source.duringRead = { gate.signal(MicSignal.MUTED) }
        read(1, 99)
        assertEquals(List(3) { 1 } + List(3) { 2 } + List(3) { 3 } + List(16) { 0 }, seen)
        assertEquals(listOf(first, first + 1), cancelled)
        assertEquals(listOf(1, 3), segments.map { it.pcm.first().toInt() })
        assertEquals(first + 2, segments.last().generation)
        assertEquals(1, source.opens)
    }

    @Test fun bufferedOrUntimedFramesNeverReachVadAfterOpen() = Rig().run {
        gate.start()
        ms = 1000
        gate.signal(MicSignal.OPEN, receivedMs = 1000)
        source.hardwareTime = { CaptureTime(995, 1015) }
        read(1, 99)
        source.hardwareTime = { null }
        read(1, 99)
        source.hardwareTime = { CaptureTime(it - 30, it - 10) }
        read(3, 1)
        read(16, 0)
        gate.signal(MicSignal.MUTED)
        assertEquals(List(3) { 1 } + List(16) { 0 }, seen)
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

    @Test fun avatarChangeCancelsAndOnlyFreshGameSignalsCanResync() = Rig().run {
        gate.start()
        gate.signal(MicSignal.OPEN)
        val old = gate.generation
        read(4, 1)
        gate.signal(MicSignal.AVATAR_CHANGED)
        gate.signal(MicSignal.MUTED, old)
        gate.signal(MicSignal.OPEN, receivedMs = ms - 1)
        read(5, 99)
        assertEquals(MicGate.State.WAITING_FOR_STATUS, gate.state)
        gate.signals(listOf(MicSignal.AVATAR_CHANGED, MicSignal.OPEN), ms)
        assertEquals(MicGate.State.OPEN, gate.state)
        assertFalse(gate.deliver(old) { error("Old avatar") })
        assertTrue(gate.deliver(gate.generation) { true })
        assertEquals(listOf(old, old + 1), cancelled)
        assertTrue(segments.isEmpty())
        assertEquals(4, seen.size)
        assertEquals(1, source.opens)
        assertEquals(0, source.closes)
    }

    @Test fun duplicateOpenDoesNotExtendChangesOnlyDeadlineAndReadMayStraddleExpiry() = Rig().run {
        gate.start()
        gate.signal(MicSignal.OPEN)
        val old = gate.generation
        read(3, 1)
        ms = 11_980
        gate.signal(MicSignal.OPEN)
        source.duringRead = { ms = 12_000 }
        read(1, 99)
        read(2, 99)
        assertEquals(MicGate.State.WAITING_FOR_STATUS, gate.state)
        assertFalse(gate.deliver(old) { error("Expired") })
        assertEquals(listOf(old), cancelled)
        assertEquals(3, seen.size)
        assertTrue(segments.isEmpty())
        gate.signal(MicSignal.OPEN)
        assertTrue(gate.deliver(gate.generation) { true })
    }

    @Test fun verifiedStatusUsesObservationTimeNotDeliveryAndLateRepliesLoseToMute() =
        Rig(MicGate.Mode.VERIFIED).run {
            gate.start()
            val old = gate.generation
            gate.signal(MicSignal.OPEN, old, observedMs = ms)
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
            gate.signal(MicSignal.OPEN)
            read(3, 2)
            val request = ms
            val requestedGeneration = gate.generation
            ms++
            gate.signal(MicSignal.MUTED)
            ms++
            gate.signal(MicSignal.OPEN, requestedGeneration, request)
            gate.signal(MicSignal.OPEN, gate.generation, request + 1)
            assertEquals(MicGate.State.MUTED, gate.state)
        }

    @Test fun normalMuteFlushesOnlyAcceptedFramesAndDoesNotExtendTailOnDuplicates() = Rig().run {
        gate.start()
        gate.signal(MicSignal.OPEN)
        val current = gate.generation
        read(6, 2)
        gate.signal(MicSignal.MUTED)
        assertEquals(AudioSegment.End.MUTED, segments.single().reason)
        assertTrue(segments.single().pcm.all { it.toInt() == 2 })
        assertTrue(gate.deliver(current) { true })
        read(6, 99)
        assertEquals(List(6) { 2 }, seen)
        ms += 19_900
        gate.signal(MicSignal.MUTED)
        assertFalse(gate.deliver(current) { error("Expired tail") })
        assertEquals(listOf(current), cancelled)
    }

    @Test fun queryingRefreshesOpenPastTwelveSecondsAndUnknownInvalidatesTail() = Rig().run {
        gate.start()
        for (now in 0L..13_000L step 500L) {
            ms = now
            gate.verifiedSignals(listOf(MicSignal.OPEN), ms)
        }
        val open = gate.generation
        assertEquals(MicGate.State.OPEN, gate.state)
        assertTrue(gate.deliver(open) { true })
        ms++
        gate.verifiedSignals(listOf(MicSignal.MUTED), ms)
        assertTrue(gate.deliver(open) { true })
        ms += 2500
        assertFalse(gate.deliver(open) { error("Lost game status") })
        assertEquals(MicGate.State.WAITING_FOR_STATUS, gate.state)
    }

    @Test fun queryTimeLimitsFreshnessButNoPreReplyAudioIsAdmitted() = Rig().run {
        gate.start()
        ms = 800
        gate.verifiedSignals(listOf(MicSignal.OPEN), 100)
        val first = gate.generation
        source.hardwareTime = { CaptureTime(790, 810) }
        read(1, 99)
        source.hardwareTime = { CaptureTime(it, it + 20) }
        read(3, 1)
        assertEquals(listOf(1, 1, 1), seen)
        ms = 2599
        assertTrue(gate.mayFinish(first))
        ms++
        assertFalse(gate.mayFinish(first))
        assertEquals(MicGate.State.WAITING_FOR_STATUS, gate.state)
    }

    @Test fun udpDuplicatesCannotKeepAStaleQueryAliveOrDowngradeItToEvents() = Rig().run {
        gate.start()
        gate.verifiedSignals(listOf(MicSignal.OPEN), 0)
        ms = 2450
        gate.signals(listOf(MicSignal.OPEN), ms)
        ms = 2500
        gate.tick()
        assertEquals(MicGate.State.WAITING_FOR_STATUS, gate.state)
        ms++
        gate.signals(listOf(MicSignal.OPEN), ms)
        assertEquals(MicGate.State.WAITING_FOR_STATUS, gate.state)
        ms++
        gate.verifiedSignals(listOf(MicSignal.OPEN), ms)
        assertEquals(MicGate.State.OPEN, gate.state)
    }

    @Test fun verifiedMuteExpiresEvenWhenNoSpeechPrecededIt() = Rig().run {
        gate.start()
        gate.verifiedSignals(listOf(MicSignal.MUTED), ms)
        assertEquals(MicGate.State.MUTED, gate.state)
        ms = 2500
        gate.tick()
        assertEquals(MicGate.State.WAITING_FOR_STATUS, gate.state)
        assertTrue(segments.isEmpty())
    }

    @Test fun sameMillisecondQueryCanConfirmOpenButCannotOverrideMute() = Rig().run {
        gate.start()
        gate.signals(listOf(MicSignal.OPEN), ms)
        gate.verifiedSignals(listOf(MicSignal.OPEN), ms)
        ms = 2500
        gate.tick()
        assertEquals(MicGate.State.WAITING_FOR_STATUS, gate.state)
        ms++
        gate.verifiedSignals(listOf(MicSignal.OPEN), ms)
        assertEquals(MicGate.State.OPEN, gate.state)
        ms++
        gate.signals(listOf(MicSignal.MUTED), ms)
        gate.verifiedSignals(listOf(MicSignal.OPEN), ms)
        assertEquals(MicGate.State.MUTED, gate.state)
    }

    @Test fun stoppedSessionCannotDeliverIntoRestartedCapture() = Rig().run {
        gate.start()
        gate.signal(MicSignal.OPEN)
        val old = gate.generation
        read(3, 1)
        source.duringRead = { gate.stop(); gate.start(); gate.signal(MicSignal.OPEN) }
        read(1, 99)
        gate.signal(MicSignal.MUTED, old)
        read(3, 2)
        read(16, 0)
        assertEquals(List(3) { 1 } + List(3) { 2 } + List(16) { 0 }, seen)
        assertEquals(2, segments.single().pcm.first().toInt())
        assertEquals(listOf(old), cancelled)
        assertEquals(2, source.opens)
        assertEquals(1, source.closes)
    }

    @Test fun lostMalformedOrDeniedCaptureStopsInsteadOfFlushing() {
        for (bad in listOf(null, ShortArray(319), ShortArray(321))) Rig().run {
            gate.start()
            gate.signal(MicSignal.OPEN)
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
