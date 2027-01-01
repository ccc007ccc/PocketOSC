package io.pocketosc.network

import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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

    @Test fun queryPortBelongsOnlyToTheMatchingGameInstance() {
        val query = quest.copy(service = OscService.QUERY, queryPort = 42750)
        val merged = oscDevices(listOf(query, quest)).single()
        assertEquals(quest.copy(queryPort = 42750), merged)
        assertNull(oscDevices(listOf(quest, query.copy(target = quest.target.copy(port = 9010)))).single().queryPort)
        assertNull(oscDevices(listOf(query, quest, query.copy(queryPort = 42751))).single().queryPort)
        assertNull(oscDevices(listOf(quest, query.copy(name = pc.name))).single { it.name == quest.name }.queryPort)
    }

    @Test fun sameDeviceUsesLoopbackForOscAndItsRealAddressForMicQueries() = runBlocking {
        val local = quest.target.endpoint!!.address as Inet4Address
        val game = quest.copy(target = quest.target.copy(port = 9101))
        val query = game.copy(service = OscService.QUERY, queryPort = 41113)
        val remote = pc.copy(queryPort = 41113)
        val devices = oscDevices(listOf(game, query, remote)).map { device ->
            device.routeLocal { address, _ -> address == local }
        }
        val loopback = OscTarget(LOCAL_OSC_HOST, 9101)
        val self = devices.single { it.target == loopback }
        assertEquals(local, self.localAddress)
        assertEquals(41113, self.queryPort)
        assertTrue(remote in devices)
        assertEquals(self, preferredOscDevice(devices, quest.name, game.target))
        assertEquals(self, preferredOscDevice(devices, "VRChat-Client-Previous", game.target))
        assertEquals(loopback, game.target.localGame(devices))
        assertEquals(quest.target, quest.target.localGame(devices))
        assertEquals(remote.target, remote.target.localGame(devices))
        assertEquals(game.target, game.target.localGame(listOf(remote)))
        val connection = CaptionConnection(muted = { device, port ->
            assertEquals(local, device.localAddress)
            assertEquals(41113, port)
            false
        })
        assertEquals(false, connection.readMuted(loopback) { devices })
        assertNull(connection.readMuted(loopback) { listOf(remote) })
        assertNull(connection.readMuted(OscTarget(LOCAL_OSC_HOST)) { devices })
    }

    @Test fun faceStatusRequiresOneDiscoveredGameAtTheSelectedHostAndPort() {
        val game = pc.copy(queryPort = 43171)
        assertEquals(game, faceQueryDevice(listOf(game, quest), game.target))
        assertNull(faceQueryDevice(listOf(game), quest.target))
        assertNull(faceQueryDevice(listOf(game), game.target.copy(port = 9102)))
        assertNull(faceQueryDevice(listOf(game, game.copy(queryPort = 43172)), game.target))
        assertNull(faceQueryDevice(listOf(pc), pc.target))
        assertNull(faceQueryDevice(listOf(game.copy(name = "OSCBridge")), game.target))
        val local = game.copy(target = OscTarget(LOCAL_OSC_HOST))
        assertNull(faceQueryDevice(listOf(local), local.target))
    }

    @Test fun nativeFaceQueryReadsOnlyTheSingleAvatarCapabilityBoolean() {
        val host = InetAddress.getByName("127.0.0.1") as Inet4Address
        fun ask(body: String, code: Int = 200): Boolean? = ServerSocket(0, 1, host).use { server ->
            server.soTimeout = 2000
            val request = CompletableFuture.supplyAsync {
                server.accept().use { client ->
                    client.soTimeout = 2000
                    val input = client.getInputStream().bufferedReader()
                    val line = input.readLine()
                    while (!input.readLine().isNullOrEmpty()) { /* Skip HTTP headers. */ }
                    client.getOutputStream().write(("HTTP/1.1 $code OK\r\nContent-Length: " +
                        body.toByteArray().size + "\r\n\r\n" + body).toByteArray())
                    line
                }
            }
            val result = queryAvatarFace(host, server.localPort) {}
            assertEquals("GET /avatar/avatarfullfacetracking?VALUE HTTP/1.1", request.get(3, TimeUnit.SECONDS))
            result
        }
        for (v in listOf(true, false))
            assertEquals(v, ask("""{"FULL_PATH":"/avatar/avatarfullfacetracking","VALUE":[$v]}"""))
        for (invalid in listOf("null", "[]", "[1]", "[false,true]", "[\"true\"]"))
            assertNull(ask("""{"VALUE":$invalid}"""))
        assertNull(ask("""{"FULL_PATH":"/avatar/parameters/UserFaceTracking","VALUE":[true]}"""))
        assertNull(ask("""{"VALUE":[true]}""", 404))
        assertNull(ask("invalid"))
    }

    @Test fun onlyExplicitMuteSelfBooleansDetermineMicState() {
        val node = JSONObject().put("FULL_PATH", "/avatar/parameters/MuteSelf").put("TYPE", "T")
        for (value in listOf(false, true)) {
            assertEquals(value, gameMuted(node.put("VALUE", JSONArray().put(value))))
        }
        for (invalid in listOf("[]", "[0]", "[1]", "[null]", "[\"false\"]", "[false,true]")) {
            assertNull(gameMuted(node.put("VALUE", JSONArray(invalid))))
        }
        assertNull(gameMuted(node.put("FULL_PATH", "/avatar/parameters/Voice").put("VALUE", JSONArray().put(false))))
        assertNull(gameMuted(JSONObject()))
    }

    @Test fun ambiguousOrReplacedDiscoveryCannotAuthorizeAudio() = runBlocking {
        val query = quest.copy(queryPort = 45678)
        var devices = listOf(query)
        val connection = CaptionConnection(muted = { _, port ->
            assertEquals(45678, port)
            devices = listOf(query.copy(queryPort = 45679))
            false
        })
        assertNull(connection.readMuted(quest.target) { devices })
        val never = CaptionConnection(muted = { _, _ -> error("No matching OSCQuery service") })
        assertNull(never.readMuted(quest.target) { listOf(quest) })
        assertNull(never.readMuted(quest.target) { listOf(query, query.copy(name = pc.name)) })
        assertNull(never.readMuted(pc.target) { listOf(query) })
    }

    @Test fun successivePollsCannotBridgeDifferentGameInstancesOrQueryPorts() = runBlocking {
        val original = quest.copy(queryPort = 45678)
        val replacement = original.copy(name = pc.name)
        val moved = replacement.copy(queryPort = 45679)
        val automatic = CaptionConnection(discovered = quest, muted = { _, _ -> false })
        assertEquals(false, automatic.readMuted(quest.target) { listOf(original) })
        assertNull(automatic.readMuted(quest.target) { listOf(replacement) })
        assertNull(automatic.readMuted(quest.target) { listOf(replacement) })

        val manual = CaptionConnection(muted = { _, _ -> false })
        assertEquals(false, manual.readMuted(quest.target) { listOf(original) })
        assertNull(manual.readMuted(quest.target) { listOf(replacement) })
        assertEquals(false, manual.readMuted(quest.target) { listOf(replacement) })
        assertNull(manual.readMuted(quest.target) { listOf(moved) })
        assertEquals(false, manual.readMuted(quest.target) { listOf(moved) })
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
