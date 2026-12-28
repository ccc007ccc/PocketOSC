package io.pocketosc.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HexagonKernelsTest {
    @Test fun aMissingOptionalRuntimeRecoversBothTasksWithoutChangingUsableDevices() {
        val cpu = GgufDevice.CPU
        val gpu = GgufDevice.VULKAN
        val npu = GgufDevice.HEXAGON
        val available = listOf(cpu, gpu)
        assertEquals(cpu to cpu, recoverDevices(npu, npu, available))
        assertEquals(gpu to cpu, recoverDevices(gpu, npu, available))
        assertEquals(cpu to gpu, recoverDevices(npu, gpu, available))
        assertNull(recoverDevices(gpu, cpu, available))
        assertNull(recoverDevices(npu, npu, available + npu))
    }

    @Test fun exactDeviceMappingDoesNotClaimAnUnrelatedNpu() {
        assertEquals(73, HexagonKernels.architectureFor(" sm8550 "))
        assertNull(qnnArch("SM8550"))
        for (target in QnnTarget.entries) {
            assertEquals(target.arch, HexagonKernels.architectureFor(target.name))
        }
        for (unknown in listOf("SM8750-Pro", "MT6993", "Tensor", "SM8350", "")) {
            assertNull(HexagonKernels.architectureFor(unknown))
        }
    }
}
