package io.pocketosc

import io.pocketosc.ui.settings.SettingsNotices
import io.pocketosc.ui.settings.UPDATE_NOTICE
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsNoticesTest {
    @Test fun aggregatesIndependentSettingsItems() {
        val notices = SettingsNotices()
        assertFalse(notices.hasAny)
        notices.set("updates", true)
        assertTrue(notices.hasAny)
        notices.set("models", true)
        notices.set("updates", false)
        assertTrue(notices.hasAny)
        notices.set("models", false)
        assertFalse(notices.hasAny)
    }

    @Test fun exposesEachNoticeAndKeepsSettingsAggregateIndependent() {
        val notices = SettingsNotices()
        assertFalse(notices.contains(UPDATE_NOTICE))
        notices.set(UPDATE_NOTICE, true)
        assertTrue(notices.contains(UPDATE_NOTICE))
        assertTrue(notices.hasAny)
        notices.set("another-setting", true)
        notices.set(UPDATE_NOTICE, false)
        assertFalse(notices.contains(UPDATE_NOTICE))
        assertTrue(notices.hasAny)
    }
}
