package io.pocketosc.network

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class OscDeviceTest {
    private val quest = OscDevice("VRChat-Client-Quest", OscTarget("192.168.1.3", 9000), OscService.UDP)
    private val pc = OscDevice("VRChat-Client-PC", OscTarget("192.168.1.5", 9100), OscService.QUERY)

    @Test fun onlyVrchatServicesAreCandidates() {
        for (name in listOf("VRChat", "VRChat-Client-123", "VRChat Client 123")) assertTrue(isVrChatService(name))
        for (name in listOf("VRCFaceTracking", "OSCBridge", "VRChat-Tool")) assertFalse(isVrChatService(name))
    }

    @Test fun udpWinsAndDistinctHostsArePreserved() {
        val udp = pc.copy(service = OscService.UDP, target = pc.target.copy(port = 9200))
        val duplicateName = pc.copy(target = quest.target)
        val devices = oscDevices(listOf(pc, duplicateName, udp))
        assertEquals(2, devices.size)
        assertTrue(udp in devices && duplicateName in devices)
        assertNull(preferredOscDevice(devices, pc.name, null))
        assertEquals(duplicateName, preferredOscDevice(devices, pc.name, quest.target))
    }

    @Test fun automaticChoiceRequiresASingleCandidateOrKnownDevice() {
        assertNull(preferredOscDevice(emptyList(), null, null))
        assertEquals(quest, preferredOscDevice(listOf(quest), null, null))
        val devices = listOf(quest, pc)
        assertNull(preferredOscDevice(devices, null, null))
        assertEquals(pc, preferredOscDevice(devices, null, pc.target))
        assertEquals(quest, preferredOscDevice(devices, quest.name, quest.target.copy(host = "192.168.1.9")))
    }

    @Test fun oneHostMayExposeMultipleGameInstances() {
        val other = pc.copy(name = "VRChat-Client-Other")
        assertEquals(2, oscDevices(listOf(pc, other)).size)
        assertEquals(pc, oscDevices(listOf(pc, pc)).single())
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
}
