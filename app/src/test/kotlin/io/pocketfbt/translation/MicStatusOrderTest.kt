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
}
