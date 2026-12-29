package io.pocketosc.translation

import io.pocketosc.extensions.AudioFrame
import io.pocketosc.extensions.ExtensionRecognizer
import io.pocketosc.extensions.ExtensionTranslator
import io.pocketosc.extensions.RecognitionEvent
import io.pocketosc.extensions.RecognitionRequest
import io.pocketosc.extensions.RecognitionSession
import io.pocketosc.extensions.TranslationRequest
import io.pocketosc.extensions.ExtensionUnavailableException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Only final events can leave the recognition boundary. Frame encoding and IPC never run on UI. */
internal class ExtensionRecognizerAdapter(
    private val engine: ExtensionRecognizer,
    private val language: String? = null,
    private val timeoutMs: Long = 30_000L,
) : StreamingRecognizer {
    override suspend fun recognize(segment: AudioSegment, onPartial: (TranslationLine) -> Unit): TranslationLine =
        recognizeFrames(onPartial) { session ->
            val samples = segment.pcm
            require(samples.isNotEmpty())
            for (offset in samples.indices step SAMPLES_PER_FRAME) {
                currentCoroutineContext().ensureActive()
                val bytes = ByteArray(AudioFrame.FRAME_BYTES)
                for (i in 0 until minOf(SAMPLES_PER_FRAME, samples.size - offset)) {
                    val sample = samples[offset + i].toInt()
                    bytes[i * 2] = sample.toByte()
                    bytes[i * 2 + 1] = (sample shr 8).toByte()
                }
                session.pushAudio(AudioFrame(bytes))
            }
        }

    internal suspend fun recognizeFrames(onPartial: (TranslationLine) -> Unit,
                                         send: suspend (RecognitionSession) -> Unit): TranslationLine =
        withTimeoutOrNull(timeoutMs) {
            val session = engine.open(RecognitionRequest(language = language))
            try {
                coroutineScope {
                    val writer = launch(Dispatchers.IO) {
                        send(session)
                        session.finish()
                    }
                    val event = session.events.first { event ->
                        if (event !is RecognitionEvent.Partial) true
                        else {
                            onPartial(TranslationLine(language ?: "und", event.text))
                            false
                        }
                    }
                    writer.cancelAndJoin()
                    when (event) {
                        is RecognitionEvent.Final -> TranslationLine(language ?: "und", event.text)
                        is RecognitionEvent.Error -> throw ExtensionUnavailableException()
                        is RecognitionEvent.Partial -> error("Expected final recognition result")
                    }
                }
            } finally {
                withContext(NonCancellable) { withTimeoutOrNull(1_000L) { session.cancel() } }
            }
        } ?: throw ExtensionUnavailableException()

    private companion object {
        const val SAMPLES_PER_FRAME = AudioFrame.FRAME_BYTES / 2
    }
}

internal class ExtensionTranslatorAdapter(
    private val engine: ExtensionTranslator,
    private val sourceLanguage: String? = null,
    private val timeoutMs: Long = 30_000L,
) : Translator {
    override suspend fun translate(source: TranslationLine, target: String): String {
        val request = TranslationRequest(source.text, sourceLanguage ?: source.language, target)
        val result = withTimeoutOrNull(timeoutMs) { engine.translate(request) }
            ?: throw ExtensionUnavailableException()
        if (!result.targetLanguage.equals(target, ignoreCase = true) || result.text.isBlank()) {
            throw ExtensionUnavailableException()
        }
        return result.text
    }
}
