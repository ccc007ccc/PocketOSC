package io.pocketosc.translation

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class MicOscTest {
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address

    @Test fun decodesOnlyStatusAndAvatarChange() {
        assertEquals(listOf(MicSignal.MUTED), osc(MUTE_ADDRESS, ",T").signals())
        assertEquals(listOf(MicSignal.OPEN), osc(MUTE_ADDRESS, ",F").signals())
        assertEquals(listOf(MicSignal.AVATAR_CHANGED), osc(AVATAR_ADDRESS, ",s", "avtr_example").signals())
        assertTrue(osc("/input/Voice", ",T").signals().isEmpty())
        assertTrue(osc(MUTE_ADDRESS, ",i").signals().isEmpty())
        assertTrue(osc(MUTE_ADDRESS, ",F", "extra").signals().isEmpty())
        assertTrue(osc(MUTE_ADDRESS, ",F").apply { this[lastIndex] = 1 }.signals().isEmpty())
    }

    @Test fun bundlesAreAtomicBoundedAndKeepWireOrder() {
        val open = osc(MUTE_ADDRESS, ",F")
        val muted = osc(MUTE_ADDRESS, ",T")
        val avatar = osc(AVATAR_ADDRESS, ",s", "avtr_example")
        assertEquals(listOf(MicSignal.OPEN, MicSignal.AVATAR_CHANGED, MicSignal.MUTED),
            bundle(open, bundle(avatar, muted)).signals())
        assertTrue(bundle(open, osc(MUTE_ADDRESS, ",i")).signals().isEmpty())
        assertTrue(bundle(open, muted).apply { ByteBuffer.wrap(this).putInt(16, Int.MAX_VALUE) }.signals().isEmpty())
        assertTrue(bundle(open, time = 3L).signals().isEmpty())
        assertTrue(bundle(bundle(bundle(bundle(open)))).signals().isEmpty())
        assertTrue(bundle(*Array(65) { open }).signals().isEmpty())
        assertTrue(ByteArray(12_000).signals().isEmpty())
        assertTrue(micSignals(open, open.size + 1).isEmpty())
    }

    @Test fun subnetComparisonHandlesPartialOctetsAndRejectsAmbiguousPrefix() {
        fun ip(s: String) = InetAddress.getByName(s) as Inet4Address
        val local = ip("192.168.0.130")
        assertTrue(sameSubnet(local, ip("192.168.0.191"), 26))
        assertFalse(sameSubnet(local, ip("192.168.0.192"), 26))
        assertFalse(sameSubnet(local, ip("192.168.1.130"), 24))
        assertFalse(sameSubnet(local, local, 0))
        assertFalse(sameSubnet(local, local, 33))
    }

    @Test fun queryAdvertisesUdpPortAndBothFilterPeer() {
        val queue = LinkedBlockingQueue<List<MicSignal>>()
        val failures = LinkedBlockingQueue<Unit>()
        MicOscReceiver.open(loopback, loopback, { events, _ -> queue.offer(events) }, { failures.add(Unit) }).use { receiver ->
            val host = get(receiver.queryPort, "/?HOST_INFO")
            assertTrue(host.startsWith("HTTP/1.1 200"))
            assertTrue(host.contains("\"OSC_PORT\":" + receiver.udpPort))
            val tree = get(receiver.queryPort, "/")
            assertTrue(tree.contains("\"FULL_PATH\":\"/avatar\",\"ACCESS\":2"))
            assertTrue(tree.contains("\"FULL_PATH\":\"$MUTE_ADDRESS\",\"ACCESS\":2"))
            assertTrue(get(receiver.queryPort, "/unexpected").startsWith("HTTP/1.1 404"))
            val other = InetAddress.getByName("127.0.0.2")
            assertEquals("", get(receiver.queryPort, "/", other))
            send(receiver.udpPort, osc(MUTE_ADDRESS, ",F"), other)
            assertNull(queue.poll(120, TimeUnit.MILLISECONDS))
            send(receiver.udpPort, bundle(osc(MUTE_ADDRESS, ",T"), osc(MUTE_ADDRESS, ",F")))
            assertEquals(listOf(MicSignal.MUTED, MicSignal.OPEN), queue.poll(2, TimeUnit.SECONDS))
            assertNull(failures.poll())
        }
    }

    private fun get(port: Int, path: String, from: InetAddress = loopback) = Socket().use { socket ->
        socket.bind(InetSocketAddress(from, 0))
        socket.connect(InetSocketAddress(loopback, port), 2_000)
        socket.soTimeout = 2_000
        socket.getOutputStream().write("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
        try { socket.getInputStream().bufferedReader().readText() }
        catch (_: java.net.SocketException) { if (from != loopback) "" else throw AssertionError("Query disconnected") }
    }

    private fun send(port: Int, bytes: ByteArray, from: InetAddress = loopback) {
        DatagramSocket(InetSocketAddress(from, 0)).use { socket ->
            socket.send(DatagramPacket(bytes, bytes.size, loopback, port))
        }
    }

    private fun ByteArray.signals() = micSignals(this, size)
    private fun osc(vararg fields: String): ByteArray = ByteArrayOutputStream().apply {
        for (field in fields) {
            write(field.toByteArray(Charsets.US_ASCII))
            do { write(0) } while (size() % 4 != 0)
        }
    }.toByteArray()

    private fun bundle(vararg frames: ByteArray, time: Long = 1L): ByteArray = ByteArrayOutputStream().apply {
        write(osc("#bundle"))
        DataOutputStream(this).apply { writeLong(time); frames.forEach { writeInt(it.size); write(it) } }
    }.toByteArray()
}
