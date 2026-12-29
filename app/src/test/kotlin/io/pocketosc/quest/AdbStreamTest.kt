package io.pocketosc.quest

import com.tananaev.adblib.AdbCrypto
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** An in-memory adbd transcript. No listener, actual shell or device key is involved. */
class AdbStreamTest {
    private class Transcript(data: ByteArray) : Socket() {
        val sent = ByteArrayOutputStream()
        private val input = data.inputStream()
        override fun getInputStream() = input
        override fun getOutputStream() = sent
        override fun setTcpNoDelay(enabled: Boolean) = Unit
        override fun setSoTimeout(timeout: Int) = Unit

        fun commands(): List<String> {
            val bytes = ByteBuffer.wrap(sent.toByteArray()).order(LITTLE_ENDIAN)
            return buildList {
                while (bytes.hasRemaining()) {
                    val name = ByteArray(4).also { bytes.get(it) }.decodeToString()
                    val arg = bytes.int
                    bytes.int
                    val length = bytes.int
                    bytes.position(bytes.position() + 8 + length)
                    add("$name-$arg")
                }
            }
        }
    }

    private fun packet(name: String, a: Int, b: Int, data: String = ""): ByteArray {
        val bytes = data.toByteArray()
        val code = ByteBuffer.wrap(name.toByteArray()).order(LITTLE_ENDIAN).int
        return ByteBuffer.allocate(24 + bytes.size).order(LITTLE_ENDIAN)
            .putInt(code).putInt(a).putInt(b).putInt(bytes.size).putInt(bytes.sumOf { it.toInt() and 255 })
            .putInt(code.inv()).put(bytes).array()
    }

    private val hello = packet("CNXN", 0x01000000, 4096, "device::")
    private val opened = packet("OKAY", 42, 1)

    @Test fun legacyAuthorizationAndSplitSamplesUseOneFixedStream() {
        val challenge = packet("AUTH", 1, 0, "a".repeat(20))
        val socket = Transcript(challenge + challenge + hello + opened +
            packet("WRTE", 42, 1, "model=Fixture\r\ncpu=cpu 10 0 0 90 0 0 0 0\r\nEN") +
            packet("WRTE", 42, 1, "D\r\ncpu=cpu 11 0 0 93 0 0 0 0\nEND\nMemTotal=100\nMemAvailable=30\nEND\n"))
        val samples = mutableListOf<Reading>()
        var connected = false
        assertThrows(EOFException::class.java) {
            runBlocking {
                AdbStream(socket).monitor(false, { AdbCrypto.generateAdbKeyPair { Base64.getEncoder().encodeToString(it) } },
                    connected = { assertFalse(it); connected = true }, sample = { samples.add(it) })
            }
        }
        assertTrue(connected)
        assertEquals(3, samples.size)
        assertEquals("Fixture", samples.last().hardware.model)
        assertEquals(25, samples[1].cpu)
        assertEquals(70, samples[2].ram)
        assertEquals(listOf("CNXN-16777216", "AUTH-2", "AUTH-3", "OPEN-1", "OKAY-1", "OKAY-1"), socket.commands())
    }

    @Test fun knownTlsEndpointCannotFallBackToLegacyAuthorizationOrPlainSamples() {
        for (response in listOf(hello, packet("AUTH", 1, 0, "a".repeat(20)))) {
            val socket = Transcript(response)
            assertThrows(WirelessAuthorizationFailed::class.java) {
                runBlocking { AdbStream(socket).monitor(true, { error("legacy key accessed") }, { fail() }, { fail() }) }
            }
            assertEquals(listOf("CNXN-16777216"), socket.commands())
        }
    }

    @Test fun invalidHeaderAndUnexpectedStreamStopBeforeAcceptingSamples() {
        val badLength = hello.copyOf().also { ByteBuffer.wrap(it).order(LITTLE_ENDIAN).putInt(12, Int.MAX_VALUE) }
        val badSum = hello.copyOf().also { it[16]++ }
        val otherStream = hello + opened + packet("WRTE", 43, 1, "model=Other\nEND\n")
        val incomplete = packet("WRTE", 42, 1, "x".repeat(4096))
        for (response in listOf(badLength, badSum, otherStream, hello + opened + incomplete + incomplete + incomplete)) {
            assertThrows(IllegalStateException::class.java) {
                runBlocking { AdbStream(Transcript(response)).monitor(false, { throw AssertionError() }, {}, { fail() }) }
            }
        }
    }
}
