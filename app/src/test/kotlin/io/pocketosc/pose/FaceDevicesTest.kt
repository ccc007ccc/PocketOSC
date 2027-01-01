package io.pocketosc.pose

import org.junit.Assert.*
import org.junit.Test

class FaceDevicesTest {
    @Test fun defaultsDoNotRequireAnOptionalRuntime() {
        val fresh = FaceDevices.restore(null, null, npuSupported = true)
        assertEquals(FaceDevice.GPU, fresh.holistic)
        assertEquals(FaceDevice.GPU, fresh.glr)
        assertNull(fresh.runtime(false))
        assertNull(fresh.runtime(true))
        assertEquals(listOf(FACE_MODEL), poseComponents().single { it.id == GLR_MODEL }.requires)
    }

    @Test fun everySupportedPairSurvivesRestartIndependently() {
        for (base in listOf(FaceDevice.CPU, FaceDevice.GPU)) for (detail in FaceDevice.entries) {
            val first = checkNotNull(FaceDevices().select(FACE_MODEL, base, false))
            val pair = checkNotNull(first.select(GLR_MODEL, detail, true))
            assertEquals(FaceDevices(base, detail), pair)
            assertEquals(pair, FaceDevices.restore(base.name, detail.name, true))
            assertNull(pair.runtime(false))
            assertEquals(if (detail == FaceDevice.NPU) "qnn" else null, pair.runtime(true))
            assertEquals(detail, pair.select(FACE_MODEL, FaceDevice.CPU, false)?.glr)
            assertEquals(base, pair.select(GLR_MODEL, FaceDevice.CPU, false)?.holistic)
        }
    }

    @Test fun rejectUnknownModelsAndUnavailableAccelerators() {
        val cpu = FaceDevices(FaceDevice.CPU, FaceDevice.CPU)
        assertNull(cpu.select("other", FaceDevice.GPU, true))
        assertNull(cpu.select(FACE_MODEL, FaceDevice.NPU, true))
        assertNull(cpu.select(GLR_MODEL, FaceDevice.NPU, false))
        assertThrows(IllegalArgumentException::class.java) { FaceDevices(holistic = FaceDevice.NPU) }
    }

    @Test fun unsupportedOrInvalidSavedNamesDoNotResetTheOtherModel() {
        assertEquals(FaceDevices(FaceDevice.CPU, FaceDevice.GPU), FaceDevices.restore("CPU", "NPU", false))
        assertEquals(FaceDevices(FaceDevice.GPU, FaceDevice.CPU), FaceDevices.restore("NPU", "CPU", true))
        assertEquals(FaceDevices(FaceDevice.CPU, FaceDevice.GPU), FaceDevices.restore("CPU", "auto", true))
        assertEquals(FaceDevices(FaceDevice.GPU, FaceDevice.NPU), FaceDevices.restore("?", "NPU", true))
    }
}
