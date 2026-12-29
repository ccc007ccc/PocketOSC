package io.pocketosc.sharing

import io.pocketosc.translation.*
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ModelChannelTest {
    private val offer = ModelOffer("Qwen", "Hy-MT")
    private val source = TranslationLine("en", "One two three.")
    private val samples = ShortArray(1600) { (it * 7919).toShort() }

    private fun clip() = AudioSegment(0, 0, 0, 100, samples, 0, AudioSegment.End.SILENCE)

    private fun frame(kind: Int, id: Int, size: Int, payload: ByteArray = byteArrayOf()): ModelFrame {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).apply { writeByte(kind); writeInt(id); writeInt(size); write(payload) }
        return ModelFrame.read(DataInputStream(bytes.toByteArray().inputStream()))
    }

    @Test fun rejectsInvalidTypesLengthsAndIdsBeforeReadingAnyPayload() {
        for ((kind, id, size) in listOf(
            Triple(0, 1, 0), Triple(ModelFrame.SPEECH, -1, 1600), Triple(ModelFrame.SPEECH, 1, 801),
            Triple(ModelFrame.SPEECH, 1, Int.MAX_VALUE), Triple(ModelFrame.TRANSLATE, 1, -1),
            Triple(ModelFrame.TRANSLATE, 1, 16_401), Triple(ModelFrame.RESULT, 0, 3),
            Triple(ModelFrame.PING, 2, 0), Triple(ModelFrame.PONG, 0, 1), Triple(ModelFrame.CANCEL, 0, 0),
        )) assertThrows(IllegalArgumentException::class.java) { frame(kind, id, size) }
        assertThrows(EOFException::class.java) { frame(ModelFrame.SPEECH, 1, 800, ByteArray(799)) }
    }

    @Test fun textAndOffersAreBoundedAndUnambiguous() {
        assertThrows(IllegalArgumentException::class.java) { ModelOffer("", "") }
        assertThrows(IllegalArgumentException::class.java) { ModelOffer("model\nname", "") }
        assertThrows(IllegalArgumentException::class.java) { ModelOffer("model\u202e.exe", "") }
        assertThrows(IllegalArgumentException::class.java) { ModelOffer("", "x".repeat(97)) }
        assertThrows(IllegalArgumentException::class.java) { ModelFrame.line(ModelFrame.RESULT, 2, "en", "x\u0000y") }
        assertThrows(IllegalArgumentException::class.java) { ModelFrame.line(ModelFrame.TRANSLATE, 1, "bad tag", "a") }
        assertThrows(IllegalArgumentException::class.java) { frame(ModelFrame.RESULT, 3, 3, "bad".toByteArray()).line() }
        val text = "蓝色 포털 🐈 こん！"
        assertEquals(TranslationLine("zh", text), ModelFrame.line(ModelFrame.RESULT, 42, "zh", text).line())
    }

    @Test fun pcmIsLittleEndianOwnedAndClearedAfterInference() = runBlocking {
        var received: ShortArray? = null
        val engines = SharedEngines(ModelOffer("ASR", ""), Recognizer {
            received = it.pcm
            assertArrayEquals(samples, it.pcm)
            assertEquals(100L, it.endMs)
            source
        }, null)
        val audio = ModelFrame.speech(1, samples)
        assertEquals(samples[1].toByte(), audio.data[2])
        assertEquals((samples[1].toInt() shr 8).toByte(), audio.data[3])
        assertEquals(source, engines.infer(audio).line())
        assertTrue(audio.data.all { it == 0.toByte() })
        assertTrue(checkNotNull(received).all { it == 0.toShort() })
        assertTrue(samples.any { it != 0.toShort() })
    }

    @Test fun unsupportedTargetAndUnsharedTasksNeverReachTheEngine() {
        val engine = SharedEngines(ModelOffer("", "MT"), null, Translator { _, _ -> error("Unexpected invocation") })
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { engine.infer(ModelFrame.line(ModelFrame.TRANSLATE, 1, "xx", "Hello")) }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { engine.infer(ModelFrame.speech(2, samples)) }
        }
    }

    private fun session(engines: SharedEngines, check: suspend CoroutineScope.(ModelClient, Socket) -> Unit) {
        runBlocking {
            withTimeout(6_000) {
                val address = InetAddress.getByName("127.0.0.1")
                ServerSocket(0, 1, address).use { listener ->
                    Socket(address, listener.localPort).use { guest ->
                        listener.accept().use { host ->
                            val client = ModelClient(ModelPeer(engines.offer, "loopback"), ModelChannel(guest))
                            val server = launch(Dispatchers.IO) {
                                try { ModelChannel(host).serve(engines) } catch (_: java.io.IOException) { }
                            }
                            val receiver = launch(Dispatchers.IO) {
                                try { client.listen() } catch (_: java.io.IOException) { }
                            }
                            try { check(client, host) }
                            finally {
                                server.cancel()
                                receiver.cancel()
                                host.close()
                                guest.close()
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun simultaneousTasksCanReplyOutOfOrder() {
        val wait = CompletableDeferred<Unit>()
        session(SharedEngines(offer, Recognizer { wait.await(); source }, Translator { line, language ->
            assertEquals(source.text, line.text)
            assertEquals("ja", language)
            "一二三"
        })) { client, _ ->
            val speech = async(start = CoroutineStart.UNDISPATCHED) { client.recognize(clip()) }
            assertEquals("一二三", client.translate(source, "ja"))
            assertFalse(speech.isCompleted)
            wait.complete(Unit)
            assertEquals(source, speech.await())
        }
    }

    @Test fun cancellationReleasesServerAndKeepsOtherRequestsWorking() {
        val started = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Unit>()
        session(SharedEngines(offer, Recognizer {
            started.complete(Unit)
            try { awaitCancellation() } finally { ended.complete(Unit) }
        }, Translator { _, _ -> "一二三" })) { client, _ ->
            val speech = launch { client.recognize(clip()) }
            started.await()
            speech.cancelAndJoin()
            ended.await()
            assertEquals("一二三", client.translate(source, "zh"))
        }
    }

    @Test fun rejectedInferenceAndDisconnectDoNotDeliverOldResults() {
        val started = CompletableDeferred<Unit>()
        session(SharedEngines(offer, Recognizer { started.complete(Unit); awaitCancellation() },
            Translator { _, _ -> error("private native detail") })) { client, host ->
            val failure = runCatching { client.translate(source, "ko") }.exceptionOrNull()
            assertTrue(failure is SharedModelFailure && failure.message == null)
            val speech = async { runCatching { client.recognize(clip()) }.exceptionOrNull() }
            started.await()
            host.close()
            assertTrue(speech.await() is SharedModelFailure)
            assertTrue(runCatching { client.recognize(clip()) }.exceptionOrNull() is SharedModelFailure)
        }
    }
}
