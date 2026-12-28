package io.pocketosc.translation

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

class HexagonKernelsTest {
    @get:Rule val temp = TemporaryFolder()
    private val kernels = listOf(79, 75, 73, 81, 85).associateWith { arch ->
        ByteArray(1_000 * arch + arch) { (arch + it).toByte() }
    }
    private val rows = kernels.map { (arch, data) ->
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        "$arch ${data.size} $hash"
    }
    private fun pack() = ByteArrayOutputStream().apply {
        XZOutputStream(this, LZMA2Options(1)).use { output -> kernels.values.forEach { output.write(it) } }
    }.toByteArray()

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

    @Test fun installsOnlyTheMatchingTargetAndSkipsAValidCache() {
        val packageBytes = pack()
        for ((arch, data) in kernels) {
            val dir = temp.newFolder()
            HexagonKernels.install(arch, rows, dir) { packageBytes.inputStream() }
            val output = checkNotNull(dir.listFiles()).single()
            assertEquals("libggml-htp-v$arch.so", output.name)
            assertArrayEquals(data, output.readBytes())
            HexagonKernels.install(arch, rows, dir) { error("cache missed") }
        }
    }

    @Test fun corruptCacheIsReplacedOnlyAfterVerification() {
        val dir = temp.newFolder()
        val stale = File(dir, "libggml-htp-v75.so")
        val wrong = ByteArray(kernels.getValue(75).size) { 90 }
        stale.writeBytes(wrong)
        val bytes = pack()
        val invalid = rows.map { if (it.startsWith("75 ")) it.dropLast(64) + "0".repeat(64) else it }
        assertThrows(IllegalStateException::class.java) {
            HexagonKernels.install(75, invalid, dir) { bytes.inputStream() }
        }
        assertArrayEquals(wrong, stale.readBytes())
        assertEquals(1, dir.listFiles()?.size)
        HexagonKernels.install(75, rows, dir) { bytes.inputStream() }
        assertArrayEquals(kernels.getValue(75), stale.readBytes())
    }

    @Test fun missingDuplicateOrTruncatedInputsLeaveNoProgram() {
        val dir = temp.newFolder()
        for (invalid in listOf(rows.drop(1), rows + rows.first())) {
            assertThrows(RuntimeException::class.java) {
                HexagonKernels.install(79, invalid, dir) { error("invalid index accepted") }
            }
        }
        assertThrows(java.io.IOException::class.java) {
            HexagonKernels.install(85, rows, dir) { pack().copyOf(32).inputStream() }
        }
        assertEquals(0, dir.listFiles()?.size)
    }
}
