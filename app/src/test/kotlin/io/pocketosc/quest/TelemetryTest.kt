package io.pocketosc.quest

import io.pocketosc.chat.Chatbox
import io.pocketosc.network.OscTarget
import io.pocketosc.network.localEndpoint
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class TelemetryTest {
    @Test fun questSample() {
        val parser = SampleParser()
        val first = parser.parse("""
            model=Quest 3
            soc=SXR2230P
            renderer=Adreno740v3
            cores=6
            android=14
            cpu=cpu 2024597 22817 695366 2468713 25921 150716 25702 0 0 0
        """)
        assertNull(first.cpu)
        val next = parser.parse("""
            cpu=cpu 2024858 22819 695557 2468844 25925 150739 25707 0 0 0
            MemTotal=7943084
            MemAvailable=799792
            gpu=54 %
        """)
        assertEquals(first.hardware, next.hardware)
        assertEquals(6, next.hardware.cores)
        assertEquals("Quest 3 · SXR2230P · Adreno740v3\nCPU 78%   GPU 54%   RAM 90%\n6.8 / 7.6 GiB", next.message)
    }

    @Test fun guestIsNotCountedTwiceAndIoWaitIsIdle() {
        val parser = SampleParser()
        parser.parse("cpu=cpu 0 0 0 0 0 0 0 0 0 0")
        assertEquals(30, parser.parse("cpu=cpu 10 1 10 60 10 3 3 3 5 1").cpu)
        assertNull(parser.parse("cpu=cpu 10 1 10 60 10 3 3 3 5 1").cpu)
        assertNull(parser.parse("cpu=cpu 0 0 0 0 0 0 0 0").cpu)
    }

    @Test fun unavailableIsDifferentFromIdle() {
        val parser = SampleParser()
        val missing = parser.parse("cpu=cpu 1 bad 2\ngpu=101 %\nMemTotal=100\nMemAvailable=110")
        assertNull(missing.cpu)
        assertNull(missing.gpu)
        assertNull(missing.ram)
        assertTrue(missing.message.contains("GPU —"))
        val idle = parser.parse("gpu=0 %\nMemTotal=512\nMemAvailable=512")
        assertEquals(0, idle.gpu)
        assertEquals(0, idle.ram)
        assertNull(parser.parse("gpu=Permission denied").gpu)
    }

    @Test fun delayedGpuAccessFillsOnlyAnAbsentNameAndNeverCachesUsage() {
        val parser = SampleParser()
        val original = parser.parse("model=Phone\nrenderer=\ngpu=")
        assertNull(original.gpu)
        val granted = parser.parse("gpuModel=Adreno830v2\ngpu=28")
        assertEquals(original.hardware.copy(renderer = "Adreno830v2"), granted.hardware)
        assertEquals(28, granted.gpu)
        val lost = parser.parse("gpuModel=Other\ngpu=")
        assertEquals(granted.hardware, lost.hardware)
        assertNull(lost.gpu)
        assertTrue(lost.message.contains("GPU —"))
        val direct = SampleParser().parse("renderer=Direct\ngpuModel=Extra\ngpu=0")
        assertEquals("Direct", direct.hardware.renderer)
        assertEquals(0, direct.gpu)
    }

    @Test fun migratingLegacyTargetsNeverMixesHostsAndPorts() {
        val quest = "192.168.1.33"
        val pc = "192.168.1.21"
        assertEquals(OscTarget(pc, 9123), OscTarget.restore(pc, "9123", quest, "9234", quest))
        assertEquals(OscTarget(pc, 9234), OscTarget.restore("", "9123", pc, "9234", quest))
        assertEquals(OscTarget(quest, 9000), OscTarget.restore("", "9123", "", "9000", quest))
        assertEquals(OscTarget(), OscTarget.restore("bad", "9123", quest, "9234", quest))
        assertEquals(OscTarget(), OscTarget.restore(pc, "70000", null, null, null))
    }

    @Test fun localOnlyStaysLocalWithAdbConnected() {
        val local = OscTarget.restore("", "9123", null, null, "192.168.1.33")
        assertNull(local.endpoint)
        assertTrue(local.tracking(175, 5).local())
        assertEquals(9123, local.port)
    }

    @Test fun onlyLocalNumericEndpoints() {
        assertEquals(5555, localEndpoint("192.168.1.2", "5555").port)
        for (ip in listOf("example.com", "1.2.3.4", "239.1.1.1", "192.168.0.300", "")) {
            assertThrows(IllegalArgumentException::class.java) { localEndpoint(ip, "5555") }
        }
        for (port in listOf("0", "65536", "-1", "")) {
            assertThrows(IllegalArgumentException::class.java) { localEndpoint("10.0.0.1", port) }
        }
    }

    @Test fun oscBooleansHaveNoPayloadAndStringsArePadded() {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { receiver ->
            receiver.soTimeout = 1500
            for (publish in listOf(true, false)) {
                Chatbox.send(localEndpoint("127.0.0.1", receiver.localPort.toString()), "头显 · 1", publish)
                val packet = DatagramPacket(ByteArray(512), 512)
                receiver.receive(packet)
                val zero = 0.toChar().toString()
                val expected = "/chatbox/input" + zero.repeat(2) + (if (publish) ",sTF" else ",sFF") +
                    zero.repeat(4) + "头显 · 1" + zero
                assertEquals(0, packet.length % 4)
                assertArrayEquals(expected.toByteArray(), packet.data.copyOf(packet.length))
            }
        }
    }

    @Test fun rejectInvalidMessages() {
        for (text in listOf("", "x".repeat(145), "a" + 0.toChar() + "b")) {
            assertThrows(IllegalArgumentException::class.java) { Chatbox.packet(text, false) }
        }
    }
}
