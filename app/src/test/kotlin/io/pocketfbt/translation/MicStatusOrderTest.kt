package io.pocketfbt.translation

import org.junit.Assert.*
import org.junit.Test

class MicStatusOrderTest {
    @Test fun delayedOpenCannotOverrideMuteOrAvatarChange() {
        val observed = mutableListOf<MicSignal>()
        val order = MicStatusOrder { states, _ -> observed.addAll(states) }
        val first = order.beginQuery()
        assertTrue(order.completeQuery(first, MicSignal.OPEN, 1))
        val stale = order.beginQuery()
        order.receive(listOf(MicSignal.MUTED, MicSignal.AVATAR_CHANGED), 2)
        assertFalse(order.completeQuery(stale, MicSignal.OPEN, 3))
        assertEquals(listOf(MicSignal.OPEN, MicSignal.MUTED, MicSignal.AVATAR_CHANGED), observed)
        assertTrue(order.completeQuery(order.beginQuery(), MicSignal.OPEN, 4))
        assertEquals(MicSignal.OPEN, observed.last())
    }

    @Test fun invalidReplyAndClosedSessionDoNotProduceGameStatus() {
        val order = MicStatusOrder { _, _ -> error("Must not publish") }
        val first = order.beginQuery()
        assertFalse(order.completeQuery(first, null, 1))
        order.close()
        assertFalse(order.completeQuery(first, MicSignal.OPEN, 2))
        order.receive(listOf(MicSignal.OPEN), 3)
        assertFalse(order.hasStatus())
    }

    @Test fun queryPortWithNoMuteValueAllowsEventOnlyModeUntilFirstVerification() {
        val sources = mutableListOf<MicStatusSource>()
        val verified = mutableListOf<Long>()
        val order = MicStatusOrder({ _, _ -> }, { _, at -> verified += at }) { sources += it }
        assertFalse(order.eventsOnly())
        order.receive(listOf(MicSignal.AVATAR_CHANGED), 1)
        assertFalse(order.eventsOnly())
        order.receive(listOf(MicSignal.OPEN), 2)
        assertFalse(order.completeQuery(order.beginQuery(), null, 4, 3))
        assertTrue(order.eventsOnly())
        assertFalse(order.completeQuery(order.beginQuery(), MicSignal.OPEN, 1_100, 5))
        assertTrue(order.completeQuery(order.beginQuery(), MicSignal.OPEN, 1_410, 1_200))
        assertEquals(listOf(1_200L), verified)
        order.receive(listOf(MicSignal.MUTED), 1_500)
        assertFalse(order.completeQuery(order.beginQuery(), null, 1_800, 1_700))
        assertFalse(order.eventsOnly())
        assertEquals(listOf(MicStatusSource.EVENT, MicStatusSource.QUERY), sources)
        order.close()
        assertFalse(order.eventsOnly())
    }

    @Test fun eventsAfterAClosedProbeDoNotRestoreFallback() {
        val order = MicStatusOrder { _, _ -> }
        order.receive(listOf(MicSignal.OPEN), 1)
        assertTrue(order.eventsOnly())
        order.close()
        order.receive(listOf(MicSignal.OPEN), 2)
        assertFalse(order.eventsOnly())
    }
}
