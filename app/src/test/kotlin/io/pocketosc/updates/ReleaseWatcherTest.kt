package io.pocketosc.updates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReleaseWatcherTest {
    @Test fun onlyConfirmedReleaseResultsChangeTheUpdateNotice() {
        assertEquals(true, updateNotice(ReleaseStatus.AVAILABLE))
        for (status in listOf(ReleaseStatus.CURRENT, ReleaseStatus.AHEAD, ReleaseStatus.UNPUBLISHED))
            assertEquals(status.name, false, updateNotice(status))
        for (status in listOf(ReleaseStatus.LIMITED, ReleaseStatus.TIMEOUT, ReleaseStatus.NETWORK, ReleaseStatus.INVALID))
            assertNull("${status.name} must not change the confirmed notice", updateNotice(status))
    }
}
