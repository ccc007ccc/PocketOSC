package io.pocketosc.translation

import io.pocketosc.extensions.AudioFrame
import io.pocketosc.extensions.ExtensionRecognizer
import io.pocketosc.extensions.ExtensionTranslator
import io.pocketosc.extensions.RecognitionEvent
import io.pocketosc.extensions.RecognitionRequest
import io.pocketosc.extensions.TranslationRequest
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

