package io.pocketosc.heart

import org.junit.Assert.*
import org.junit.Test

class HeartRateTest {
    @Test fun readsUnsignedShortAndLongValues() {
        assertEquals(185, heartRate(byteArrayOf(0, 185.toByte())))
        assertEquals(259, heartRate(byteArrayOf(1, 3, 1)))
        assertEquals(72, heartRate(byteArrayOf(6, 72)))
        assertEquals(73, heartRate(byteArrayOf(2, 73)))
        assertEquals(71, heartRate(byteArrayOf(0x1f, 71, 0, 1, 2, 3, 4, 5, 6)))
        assertEquals(70, heartRate(byteArrayOf(8, 70, 0, 1)))
    }

    @Test fun discardsNoContactTruncationAndImpossibleValues() {
        for (packet in listOf(byteArrayOf(), byteArrayOf(0), byteArrayOf(1, 60), byteArrayOf(4, 72),
            byteArrayOf(8, 72, 1), byteArrayOf(16, 75), byteArrayOf(16, 75, 1), byteArrayOf(0, 0),
            byteArrayOf(1, 45, 1), byteArrayOf(0, 66, 1))) {
            assertNull(packet.contentToString(), heartRate(packet))
        }
    }
}
