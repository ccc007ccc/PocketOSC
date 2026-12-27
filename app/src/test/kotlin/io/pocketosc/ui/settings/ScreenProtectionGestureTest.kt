package io.pocketosc.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenProtectionGestureTest {
    @Test fun idleIsBlackAndRevealedLockExpires() {
        val gesture = ScreenProtectionGesture()
        assertFalse(gesture.visible(500))
        gesture.reveal(500)
        assertTrue(gesture.visible(1_899))
        assertFalse(gesture.visible(1_900))
        assertEquals(0f, gesture.progress(1_300))
    }

    @Test fun progressTracksTheFullSecond() {
        val gesture = ScreenProtectionGesture()
        gesture.press(200)
        assertTrue(gesture.visible(200))
        assertEquals(0f, gesture.progress(200))
        assertEquals(.5f, gesture.progress(700))
        assertTrue(gesture.progress(1_199) < 1f)
        assertEquals(1f, gesture.progress(1_200))
        assertTrue(gesture.release(1_200))
        assertEquals(0f, gesture.progress(1_201))
    }

    @Test fun releasingEarlyAndCancellingNeverCarryProgressToTheNextHold() {
        val gesture = ScreenProtectionGesture()
        gesture.press(100)
        assertFalse(gesture.release(1_099))
        gesture.press(1_100)
        assertEquals(.1f, gesture.progress(1_200))
        gesture.reset()
        assertFalse(gesture.visible(1_200))
        assertFalse(gesture.release(3_000))
        gesture.press(3_100)
        assertTrue(gesture.release(4_100))
    }
}
