package io.pocketosc.quest

import org.junit.Assert.*
import org.junit.Test

class WirelessDevicesTest {
    private val host = "192.168.1.15"
    private val guid = "adb-Fixture-123456"
    private val tls = AdbDevice(AdbService.TLS, guid, host, 37642)
    private val tcp = AdbDevice(AdbService.TCP, guid, host, 5555)

    @Test fun codeHasExactlySixAsciiDigitsIncludingLeadingZeroes() {
        assertTrue(validPairingCode("000001"))
        assertTrue(validPairingCode("123456"))
        for (invalid in listOf("", "12345", "1234567", "12345 ", "-12345", "０００００１", "١٢٣٤٥٦")) {
            assertFalse(validPairingCode(invalid))
        }
    }

    @Test fun qrAndInvalidServicesAreNotCodePairingTargets() {
        assertTrue(adbServiceName(AdbService.PAIR, guid))
        for (name in listOf("studio-8080", "Studio-qr", "", "a".repeat(64), "abc\nxyz", " \u0000")) {
            assertFalse(adbServiceName(AdbService.PAIR, name))
        }
    }

    @Test fun automaticConnectionRequiresUniqueDeviceAndTheNormalPort() {
        val stray = listOf(tcp, tls.copy(service = AdbService.PAIR), tls.copy(port = 44222),
            tls.copy(name = "other"), tls.copy(host = "192.168.1.22"))
        assertNull(stray.connectionFor(guid, host, null, 44222))
        assertEquals(tls, (stray + tls).connectionFor(guid, host, null, 44222))
        assertNull((stray + tls).connectionFor(guid, host, null))
        assertNull(listOf(tls, tls.copy(port = 8899)).connectionFor(guid, host, null))
    }

    @Test fun pendingPortDoesNotClaimAnAdvertisedTcpServiceOrAnotherDevice() {
        val pending = WirelessDevice(host, null, guid)
        val devices = WirelessDevices(null).apply { remember(pending) }
        val saved = WirelessDevices(devices.encode())
        assertFalse(saved.known(tcp))
        assertTrue(saved.known(tls))
        assertNull(saved.target(host, tcp.port, tcp))
        assertEquals(pending, saved.target(host, tls.port, null))
        assertEquals(guid, saved.target(host, tls.port, tls)?.guid)
        assertNull(saved.target(host, tls.port, tls.copy(name = "unfamiliar"))?.guid)
        assertNull(saved.target("10.0.0.2", tls.port, null))
    }

    @Test fun confirmedEndpointIsProtectedEvenWhenAlsoAdvertisedAsTcp() {
        val devices = WirelessDevices(null)
        val confirmed = WirelessDevice(host, tls.port, guid)
        devices.remember(WirelessDevice(host, null, guid))
        devices.remember(confirmed)
        assertNull(devices.target(host, tcp.port, null))
        assertEquals(confirmed, devices.target(host, tls.port, tcp.copy(port = tls.port)))
        assertEquals(confirmed, WirelessDevices(devices.encode()).target(host, tls.port, null))
        val manual = WirelessDevice("10.0.0.18", 40999, null)
        devices.remember(manual)
        assertEquals(manual, WirelessDevices(devices.encode()).target(manual.host, manual.port!!, null))
    }

    @Test fun lastAddressWinsForEachDeviceWithoutOverwritingOtherPairings() {
        val devices = WirelessDevices(null)
        devices.remember(WirelessDevice(host, tls.port, guid))
        devices.remember(WirelessDevice("10.0.0.4", 50000, "second"))
        val moved = tls.copy(host = "10.0.0.2", port = 39444)
        assertTrue(devices.known(moved))
        devices.remember(checkNotNull(devices.target(moved.host, moved.port, moved)))
        val saved = WirelessDevices(devices.encode())
        assertNull(saved.target(host, tls.port, null))
        assertEquals(guid, saved.target(moved.host, moved.port, null)?.guid)
        assertTrue(saved.known(tls.copy(name = "second")))
    }

    @Test fun malformedPreferencesDoNotCreatePendingOrTrustedEntries() {
        val bad = listOf("not-json", "{}", "[]", """[["$host",0,"$guid"],["$host",65536,"$guid"],
            ["$host","5555","$guid"],["$host",true,"$guid"],["$host",null,null],["$host",5555," "],
            ["$host",5555],["  $host",null,"$guid"],["example.com",null,"$guid"],["8.8.8.8",null,"$guid"]]""")
        for (source in bad) {
            val devices = WirelessDevices(source)
            assertFalse(devices.known(tls))
            assertNull(devices.target(host, 5555, null))
            assertEquals("[]", devices.encode())
        }
    }

    @Test fun retainedHistoryIsBoundedAndRecentEntriesSurvive() {
        val devices = WirelessDevices(null)
        repeat(40) { devices.remember(WirelessDevice(host, 6000 + it, "fixture-$it")) }
        val saved = WirelessDevices(devices.encode())
        assertFalse(saved.known(tls.copy(name = "fixture-7")))
        for (i in 8..39) assertEquals("fixture-$i", saved.target(host, 6000 + i, null)?.guid)
    }
}
