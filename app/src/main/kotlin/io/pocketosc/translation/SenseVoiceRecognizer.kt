package io.pocketosc.translation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import io.pocketosc.components.ComponentFiles
import io.pocketosc.components.ComponentRepository
import io.pocketosc.components.NativeLibraries
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

/** CPU execution on the same verified ONNX Runtime used by tracking. */
internal class SenseVoiceRecognizer(repository: ComponentRepository, owner: CoroutineScope) : OfflineRecognizer {
    private val model = NativeModel(owner, acquire = { repository.acquire(SENSE_COMPONENT) },
        open = { files -> SenseVoiceSession.open(files) }, close = SenseVoiceSession::close)

    override val warmState = model.warmState
    fun unload() = model.unload()
    override suspend fun unloadAndWait() = model.unloadAndWait()
    override fun retainWarm(value: Boolean) = model.retain(value)
    override suspend fun warm() = model.warm { it.predict(ShortArray(16_000)) }

    override suspend fun recognize(segment: AudioSegment): TranslationLine {
        require(segment.pcm.size in 400..16 * 16_000)
        // The CTC graph sometimes emits a word for a digitally muted buffer.
        // Keep the silence floor well below even the weakest VAD onset.
        if (segment.pcm.none { it > 16 || it < -16 }) return TranslationLine("und", "")
        return model.run { it.predict(segment.pcm) }
    }
}

/** NativeModel owns all access to this session, including the reusable output buffer. */
private class SenseVoiceSession private constructor(
    private val env: OrtEnvironment, private val session: OrtSession, directory: File,
) {
    private val metadata = session.metadata.customMetadata
    private val features = SenseVoiceFeatures(metadata)
    private val language = metadata.getValue("lang_auto").toInt()
    private val textNorm = metadata.getValue("with_itn").toInt()
    private val decoder = File(directory, SENSE_TOKENS).useLines {
        SenseVoiceDecoder(it, metadata.getValue("vocab_size").toInt())
    }
    private var scores = FloatBuffer.allocate(0)

    init {
        check(metadata["model_type"] == "sense_voice_ctc" && metadata["version"] == "2")
        check(session.inputNames == setOf("x", "x_length", "language", "text_norm"))
        check(session.outputNames == setOf("logits") && decoder.vocabularySize == 25_055)
    }

    companion object {
        fun open(files: ComponentFiles): SenseVoiceSession {
            // Prepare the signed libraries before the first use of the Java bindings.
            NativeLibraries.prepare(files)
            val directory = files.directory(SENSE_COMPONENT)
            val env = OrtEnvironment.getEnvironment()
            env.setTelemetry(false)
            val session = OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 6))
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                // An isolated long clip should not permanently enlarge the CPU arena.
                options.setCPUArenaAllocator(false)
                options.setMemoryPatternOptimization(false)
                env.createSession(File(directory, SENSE_FILE).absolutePath, options)
            }
            try {
                return SenseVoiceSession(env, session, directory)
            } catch (failure: Throwable) {
                closeNative(failure) { session.close() }
                throw failure
            }
        }
    }

    suspend fun predict(pcm: ShortArray): TranslationLine {
        val context = currentCoroutineContext()
        val values = features.extract(pcm) { context.ensureActive() }
        context.ensureActive()
        val rows = values.size / SenseVoiceFeatures.WIDTH
        // Four query rows precede the acoustic rows (language, emotion, event, ITN).
        val outputRows = rows + 4
        val count = outputRows * decoder.vocabularySize
        if (scores.capacity() < count) {
            scores = ByteBuffer.allocateDirect(count * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
        }
        scores.clear()
        scores.limit(count)
        fun scalar(value: Int) = OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(value)), longArrayOf(1))
        val inputs = mutableMapOf<String, OnnxTensor>()
        try {
            inputs["x"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(values),
                longArrayOf(1, rows.toLong(), SenseVoiceFeatures.WIDTH.toLong()))
            inputs["x_length"] = scalar(rows)
            inputs["language"] = scalar(language)
            inputs["text_norm"] = scalar(textNorm)
            val shape = longArrayOf(1, outputRows.toLong(), decoder.vocabularySize.toLong())
            OnnxTensor.createTensor(env, scores, shape).use { output ->
                infer(inputs, output)
            }
            scores.rewind()
            return decoder.decode(scores) { context.ensureActive() }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    private suspend fun infer(inputs: Map<String, OnnxTensor>, output: OnnxTensor) {
        OrtSession.RunOptions().use { options ->
            suspendCancellableCoroutine<Unit> { waiter ->
                // The synchronous run remains inside the lease until it returns.
                // A cancellation callback on another thread may request an early
                // stop, but must never access options after close().
                var running = true
                waiter.invokeOnCancellation {
                    synchronized(options) {
                        if (running) {
                            try { options.setTerminate(true) }
                            catch (_: OrtException) { /* Wait for the current graph call to finish. */ }
                        }
                    }
                }
                try {
                    if (waiter.isActive) {
                        session.run(inputs, emptySet(), mapOf("logits" to output), options).use { }
                        waiter.resume(Unit)
                    }
                } catch (failure: OrtException) {
                    if (waiter.isActive) waiter.resumeWithException(failure)
                } finally {
                    synchronized(options) { running = false }
                }
            }
        }
    }

    fun close() = session.close()
}
