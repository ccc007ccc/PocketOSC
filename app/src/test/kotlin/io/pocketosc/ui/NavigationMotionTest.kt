package io.pocketosc.ui

import org.junit.Assert.*
import org.junit.Test

class NavigationMotionTest {
    @Test fun directSelectionShowsOnlyTheTwoIntendedHeadings() {
        for ((from, to) in listOf(0f to 4, 4f to 0, 1.12f to 4, 3.15f to 1)) {
            val jump = DirectJump(from, to)
            val origin = from.toInt()
            val sign = if (from < to) 1f else -1f
            for (step in 0..10) {
                val fraction = step / 10f
                val position = from + fraction * (to - from)
                assertEquals(-sign * fraction, jump.offset(origin, position), .00001f)
                assertEquals(sign * (1f - fraction), jump.offset(to, position), .00001f)
                for (other in 0..4) if (other != origin && other != to)
                    assertEquals(1f, jump.offset(other, position), 0f)
            }
        }
    }

    @Test fun theLensFlattensThenReboundsInEitherDirection() {
        for (hz in listOf(60, 90, 120, 144)) {
            val left = TabFlex(0f)
            val right = TabFlex(0f)
            val frames = (1..hz * 2).map { i ->
                val time = i / hz.toFloat()
                val center = 560f * time.coerceAtMost(.25f)
                val a = left.step(-center, 82f, time < .25f, 1f / hz)
                val b = right.step(center, 82f, time < .25f, 1f / hz)
                assertEquals(a?.along, b?.along)
                assertEquals(a?.across, b?.across)
                if (a != null && b != null) assertEquals(a.drift, -b.drift, .00001f)
                b
            }
            assertTrue(frames.take(hz / 4).filterNotNull().any { it.along > 1.06f && it.across < .94f })
            assertTrue(frames.drop(hz / 4).filterNotNull().any { it.along < .96f && it.across > 1.04f })
            assertNull(frames.last())
        }
    }

    @Test fun rapidReversalsAndLongFramesStayBoundedAndResetIsImmediate() {
        val flex = TabFlex(0f)
        repeat(500) { step ->
            val target = if (step % 20 < 10) 240f else 0f
            val t = if (step % 27 == 0) .5f else .008f
            val frame = flex.step(target, 70f, true, t) ?: return@repeat
            assertTrue(frame.along in .70f..1.30f && frame.across in .70f..1.30f)
            assertTrue(frame.drift in -10f..10f)
        }
        flex.reset(28f)
        assertNull(flex.step(28f, 70f, false, .016f))
    }
}
