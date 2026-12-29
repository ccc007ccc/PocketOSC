package io.pocketosc.translation

import io.pocketosc.extensions.AudioFrame
import io.pocketosc.extensions.ExtensionRecognizer
import io.pocketosc.extensions.ExtensionTranslator
import io.pocketosc.extensions.RecognitionEvent
import io.pocketosc.extensions.RecognitionRequest
import io.pocketosc.extensions.RecognitionSession
import io.pocketosc.extensions.TranslationRequest
import io.pocketosc.extensions.TranslationResult
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Adapts the stable extension API to PocketOSC's existing segment-based official interfaces. */
internal class ExtensionRecognizerAdapter(
    private val engine: ExtensionRecognizer,
    private val language: String? = null,
) : StreamingRecognizer {
    override suspend fun recognize(segment: AudioSegment): TranslationLine = recognize(segment) { }

    override suspend fun recognize(
        segment: AudioSegment,
        onPartial: (TranslationLine) -> Unit,
    ): TranslationLine {
        val session = engine.open(RecognitionRequest(language = language))
        return coroutineScope {
            val terminal = async {
                withTimeout(60_000L) {
                    session.events.first { event ->
                        when (event) {
                            is RecognitionEvent.Partial -> {
                                onPartial(TranslationLine(language ?: "und", event.text))
                                false
                            }
                            is RecognitionEvent.Final, is RecognitionEvent.Error -> true
                        }
                    }
                }
            }
            try {
                for (frame in segment.frames()) session.pushAudio(frame)
                session.finish()
                when (val event = terminal.await()) {
                    is RecognitionEvent.Final -> TranslationLine(language ?: "und", event.text)
                    is RecognitionEvent.Error -> throw ExtensionAdapterException(event.code, event.message)
                    is RecognitionEvent.Partial -> error("Recognition session ended with partial result")
                }
            } finally {
                terminal.cancel()
                session.cancel()
            }
        }
    }
}

internal class ExtensionTranslatorAdapter(
    private val engine: ExtensionTranslator,
    private val sourceLanguage: String? = null,
) : Translator {
    override suspend fun translate(source: TranslationLine, target: String): String =
        engine.translate(TranslationRequest(source.text, sourceLanguage ?: source.language, target)).text
}

/** Adapts a complete-utterance recognizer to the streaming extension contract.
 * Engines that only support batch inference emit one final event after finish. */
internal class BufferedExtensionRecognizer(
    private val recognize: suspend (RecognitionRequest, AudioSegment) -> TranslationLine,
    private val closeEngine: () -> Unit = {},
) : ExtensionRecognizer, AutoCloseable {
    private val closed = AtomicBoolean(false)

    override suspend fun open(request: RecognitionRequest): RecognitionSession = BufferedRecognitionSession(request, recognize)

    override fun close() {
        if (closed.compareAndSet(false, true)) closeEngine()
    }
}

private class BufferedRecognitionSession(
    private val request: RecognitionRequest,
    private val recognize: suspend (RecognitionRequest, AudioSegment) -> TranslationLine,
) : RecognitionSession {
    private val output = Channel<RecognitionEvent>(Channel.BUFFERED)
    private var audio = ByteArray(4_096)
    private var audioSize = 0
    private var finished = false
    private var cancelled = false
    override val events = output.receiveAsFlow()

    override suspend fun pushAudio(frame: AudioFrame) {
        check(!finished && !cancelled) { "Recognition session is closed" }
        val required = audioSize + frame.pcm16le.size
        require(required <= MAX_AUDIO_BYTES) { "Recognition audio is too long" }
        if (required > audio.size) audio = audio.copyOf(maxOf(required, minOf(MAX_AUDIO_BYTES, audio.size * 2)))
        frame.pcm16le.copyInto(audio, audioSize)
        audioSize = required
    }

    override suspend fun finish() {
        check(!finished && !cancelled) { "Recognition session is closed" }
        finished = true
        val bytes = audio.copyOf(audioSize)
        clearAudio()
        try {
            require(bytes.isNotEmpty() && bytes.size % 2 == 0) { "Recognition audio is empty" }
            val pcm = ShortArray(bytes.size / 2)
            val source = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (index in pcm.indices) pcm[index] = source.short
            try {
                val durationMs = pcm.size * 1_000L / AudioFrame.SAMPLE_RATE_HZ
                val segment = AudioSegment(0L, 0L, 0L, durationMs, pcm, 0, AudioSegment.End.HARD_LIMIT)
                val result = recognize(request, segment)
                if (result.text.isBlank()) output.trySend(RecognitionEvent.Error("no_speech", "No speech was recognized."))
                else output.trySend(RecognitionEvent.Final(result.text))
            } finally {
                pcm.fill(0)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            output.trySend(RecognitionEvent.Error("engine_error", "The recognition engine failed."))
        } finally {
            bytes.fill(0)
            output.close()
        }
    }

    override suspend fun cancel() {
        if (cancelled) return
        cancelled = true
        clearAudio()
        output.cancel()
    }

    private fun clearAudio() {
        audio.fill(0)
        audioSize = 0
    }

    private companion object {
        const val MAX_AUDIO_BYTES = 16_000 * 2 * 16
    }
}

internal class BufferedExtensionTranslator(
    private val translate: suspend (TranslationRequest) -> TranslationResult,
    private val closeEngine: () -> Unit = {},
) : ExtensionTranslator, AutoCloseable {
    private val closed = AtomicBoolean(false)
    override suspend fun translate(request: TranslationRequest): TranslationResult = translate.invoke(request)
    override fun close() {
        if (closed.compareAndSet(false, true)) closeEngine()
    }
}

internal class ExtensionAdapterException(val code: String, override val message: String) : RuntimeException(message)

private fun AudioSegment.frames(): List<AudioFrame> {
    val bytes = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    pcm.forEach(bytes::putShort)
    val source = bytes.array()
    val result = ArrayList<AudioFrame>((source.size + AudioFrame.FRAME_BYTES - 1) / AudioFrame.FRAME_BYTES)
    var offset = 0
    while (offset < source.size) {
        val frame = ByteArray(AudioFrame.FRAME_BYTES)
        val count = minOf(frame.size, source.size - offset)
        source.copyInto(frame, 0, offset, offset + count)
        result += AudioFrame(frame)
        offset += count
    }
    if (result.isEmpty()) result += AudioFrame(ByteArray(AudioFrame.FRAME_BYTES))
    return result
}

