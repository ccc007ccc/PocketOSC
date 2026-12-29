package io.pocketosc.extensions

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanExtensionProtocolTest {
    @Test fun optionalInstanceKeepsTheRouteAfterMovingAndMalformedIdsAreIgnored() {
        val id = "org.example.vosk"
        val instance = "6e51aafb-cd0e-4879-86e3-e9512b144b5a"
        val attributes = mapOf("device" to instance.toByteArray())
        assertEquals("lan:$id@$instance", lanExtensionRoute(id, "192.168.0.3", 2001, attributes))
        assertEquals("lan:$id@$instance", lanExtensionRoute(id, "192.168.0.6", 9001, attributes))
        assertEquals("lan:$id@192.168.0.3:2001", lanExtensionRoute(id, "192.168.0.3", 2001, emptyMap()))
        assertNull(lanExtensionRoute(id, "192.168.0.3", 2001, mapOf("device" to null)))
        assertNull(lanExtensionRoute(id, "192.168.0.3", 2001, mapOf("device" to "x".repeat(36).toByteArray())))
    }

    @Test fun handshakeAndLengthPrefixedPacketsUseStableWireValues() {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { wire ->
            LanExtensionWire.writeHandshake(wire, "org.example.engine", EXTENSION_API_VERSION)
            LanExtensionWire.write(wire, ExtensionServiceProtocol.PUSH_AUDIO, byteArrayOf(1, 2, 3))
        }
        DataInputStream(ByteArrayInputStream(output.toByteArray())).use { input ->
            assertEquals(LanExtensionWire.MAGIC, input.readInt())
            assertEquals(LanExtensionWire.PROTOCOL_VERSION, input.readInt())
            assertEquals(EXTENSION_API_VERSION, input.readInt())
            val name = ByteArray(input.readInt()).also(input::readFully).decodeToString()
            assertEquals("org.example.engine", name)
            val packet = LanExtensionWire.read(input)
            assertEquals(ExtensionServiceProtocol.PUSH_AUDIO, packet.type())
            assertArrayEquals(byteArrayOf(1, 2, 3), packet.payload())
        }
    }

    @Test fun advertisementRejectsTooLargeFieldsBeforeSending() {
        val manifest = ExtensionManifest("org.example.longname", "x".repeat(128), version = "1.0.0",
            capabilities = setOf(ExtensionCapability.TRANSLATION), runtimes = setOf(ExtensionRuntime.LAN))
        val error = runCatching { LanExtensionAdvertisement.attributes(manifest) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test fun wireRejectsPacketThatExceedsTheDocumentedLimit() {
        val error = runCatching {
            LanExtensionWire.write(DataOutputStream(ByteArrayOutputStream()), 1,
                ByteArray(LanExtensionWire.MAX_PACKET_BYTES))
        }.exceptionOrNull()
        assertTrue(error is IOException)
    }

    @Test fun tcpTranslationUsesTheAdvertisedExtensionAndReturnsOnlyItsReply() {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val serverFailure = AtomicReference<Throwable?>()
        val serverThread = thread {
            try {
                server.accept().use { socket ->
                    val input = DataInputStream(socket.getInputStream())
                    assertEquals(LanExtensionWire.MAGIC, input.readInt())
                    assertEquals(LanExtensionWire.PROTOCOL_VERSION, input.readInt())
                    assertEquals(EXTENSION_API_VERSION, input.readInt())
                    val idLength = input.readInt()
                    assertEquals("org.example.translate", ByteArray(idLength).also(input::readFully).decodeToString())
                    val packet = LanExtensionWire.read(input)
                    assertEquals(ExtensionServiceProtocol.TRANSLATE, packet.type())
                    val payload = packet.payload()
                    val request = DataInputStream(ByteArrayInputStream(payload))
                    assertEquals("hello", readString(request))
                    assertNull(if (request.readBoolean()) readString(request) else null)
                    assertEquals("zh-CN", readString(request))

                    val response = ByteArrayOutputStream()
                    DataOutputStream(response).use { out ->
                        writeString(out, "你好")
                        out.writeBoolean(false)
                        writeString(out, "zh-CN")
                    }
                    LanExtensionWire.write(DataOutputStream(socket.getOutputStream()),
                        ExtensionServiceProtocol.EVENT_TRANSLATION_RESULT, response.toByteArray())
                }
            } catch (error: Throwable) {
                serverFailure.set(error)
            }
        }
        try {
            val manifest = ExtensionManifest("org.example.translate", "Translate", version = "1.0.0",
                capabilities = setOf(ExtensionCapability.TRANSLATION), runtimes = setOf(ExtensionRuntime.LAN))
            val host = LanExtensionHost("lan:org.example.translate@127.0.0.1:${server.localPort}", manifest,
                InetSocketAddress(InetAddress.getLoopbackAddress(), server.localPort), null, "Translate")
            val result = kotlinx.coroutines.runBlocking {
                LanExtensionClient(host).translate(TranslationRequest("hello", targetLanguage = "zh-CN"))
            }
            assertEquals("你好", result.text)
            assertEquals("zh-CN", result.targetLanguage)
            serverThread.join(2_000)
            assertNull(serverFailure.get())
        } finally {
            server.close()
        }
    }

    @Test fun closingLanClientClosesAnActiveRecognitionSocket() {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val accepted = CountDownLatch(1)
        val peerClosed = CountDownLatch(1)
        val serverThread = thread {
            try {
                server.accept().use { socket ->
                    val input = DataInputStream(socket.getInputStream())
                    assertEquals(LanExtensionWire.MAGIC, input.readInt())
                    input.readInt()
                    input.readInt()
                    val idLength = input.readInt()
                    ByteArray(idLength).also(input::readFully)
                    assertEquals(ExtensionServiceProtocol.OPEN_RECOGNITION, LanExtensionWire.read(input).type())
                    accepted.countDown()
                    runCatching { input.readInt() }
                    peerClosed.countDown()
                }
            } finally {
                server.close()
            }
        }
        val manifest = ExtensionManifest("org.example.recognize", "Recognizer", version = "1.0.0",
            capabilities = setOf(ExtensionCapability.SPEECH_RECOGNITION), runtimes = setOf(ExtensionRuntime.LAN))
        val host = LanExtensionHost("lan:org.example.recognize@127.0.0.1:${server.localPort}", manifest,
            InetSocketAddress(InetAddress.getLoopbackAddress(), server.localPort), null, "Recognizer")
        val client = LanExtensionClient(host)
        kotlinx.coroutines.runBlocking {
            client.open(RecognitionRequest(language = "en-US"))
        }
        assertTrue(accepted.await(2, TimeUnit.SECONDS))
        client.close()
        assertTrue(peerClosed.await(2, TimeUnit.SECONDS))
        serverThread.join(2_000)
    }

    @Test fun cancelInterruptsStalledReadsAndLeavesTheClientReusable() = runBlocking {
        ServerSocket(0, 2, InetAddress.getLoopbackAddress()).use { server ->
            val manifest = ExtensionManifest("org.example.translate", "Translate", version = "1.0.0",
                capabilities = setOf(ExtensionCapability.TRANSLATION), runtimes = setOf(ExtensionRuntime.LAN))
            val client = LanExtensionClient(LanExtensionHost("lan:test", manifest,
                InetSocketAddress(InetAddress.getLoopbackAddress(), server.localPort), null, "Translate"))
            server.soTimeout = 3_000
            try {
                repeat(2) {
                    val job = launch(Dispatchers.IO) {
                        client.translate(TranslationRequest("hello", targetLanguage = "zh"))
                    }
                    server.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val input = DataInputStream(socket.getInputStream())
                        LanExtensionWire.readHandshake(input)
                        assertEquals(ExtensionServiceProtocol.TRANSLATE, LanExtensionWire.read(input).type())
                        job.cancel()
                        assertEquals(-1, input.read())
                        withTimeout(2_000L) { job.join() }
                    }
                }
            } finally { client.close() }
        }
    }

    private fun readString(input: DataInputStream): String =
        ByteArray(input.readInt()).also(input::readFully).decodeToString()

    private fun writeString(output: DataOutputStream, value: String) {
        val bytes = value.encodeToByteArray()
        output.writeInt(bytes.size)
        output.write(bytes)
    }
}
