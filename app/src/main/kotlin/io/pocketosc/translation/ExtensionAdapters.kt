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
import kotlinx.coroutines.selects.select
import java.util.concurrent.atomic.AtomicBoolean

internal const val EXTENSION_FAILED = "扩展请求失败。请检查扩展配置、后台权限或局域网连接。"
internal const val EXTENSION_TRANSLATING = "扩展翻译中…"

private suspend inline fun <T> extensionCall(block: () -> T): T = try {
    block()
} catch (cancel: CancellationException) {
    throw cancel
} catch (_: Exception) {
    currentCoroutineContext().ensureActive()
    throw ExtensionUnavailableException()
}

/** Only final events can leave the recognition boundary. Frame encoding and IPC never run on UI. */
internal class ExtensionRecognizerAdapter(
    private val engine: ExtensionRecognizer,
    private val language: String? = null,
    private val timeoutMs: Long = 30_000L,
) : FrameRecognizer {
    override suspend fun recognize(stream: SpeechStream, onPartial: (TranslationLine) -> Unit): TranslationLine =
        recognizeFrames(onPartial, live = true) { session ->
            stream.consume { samples -> session.pushPcm(samples, 0) }
        }

    override suspend fun recognize(segment: AudioSegment, onPartial: (TranslationLine) -> Unit): TranslationLine =
        recognizeFrames(onPartial) { session ->
            val samples = segment.pcm
            require(samples.isNotEmpty())
            for (offset in samples.indices step SAMPLES_PER_FRAME) {
                currentCoroutineContext().ensureActive()
                session.pushPcm(samples, offset)
            }
        }

    private suspend fun RecognitionSession.pushPcm(samples: ShortArray, offset: Int) {
        val bytes = ByteArray(AudioFrame.FRAME_BYTES)
        try {
            for (i in 0 until minOf(SAMPLES_PER_FRAME, samples.size - offset)) {
                val sample = samples[offset + i].toInt()
                bytes[i * 2] = sample.toByte()
                bytes[i * 2 + 1] = (sample shr 8).toByte()
            }
            pushAudio(AudioFrame(bytes))
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun recognizeFrames(onPartial: (TranslationLine) -> Unit, live: Boolean = false,
                                        send: suspend (RecognitionSession) -> Unit): TranslationLine =
        extensionCall {
            withTimeoutOrNull(timeoutMs) {
                val session = engine.open(RecognitionRequest(language = language))
                try {
                    coroutineScope {
                        val sent = AtomicBoolean(false)
                        val reader = async(start = CoroutineStart.UNDISPATCHED) {
                            session.events.first { event ->
                                if (event !is RecognitionEvent.Partial) true
                                else {
                                    onPartial(TranslationLine(sourceTag(event.language), event.text))
                                    false
                                }
                            }
                        }
                        val writer = async(Dispatchers.IO) {
                            send(session)
                            sent.set(true)
                            session.finish()
                        }
                        val event = try {
                            select {
                                reader.onAwait { it }
                                writer.onAwait { reader.await() }
                            }
                        } finally {
                            writer.cancel()
                            reader.cancel()
                        }
                        // A live provider may not publish a guessed final before the actual cut.
                        if (live && !sent.get()) throw ExtensionUnavailableException()
                        when (event) {
                            is RecognitionEvent.Final -> TranslationLine(sourceTag(event.language), event.text)
                            is RecognitionEvent.Error -> throw ExtensionUnavailableException()
                            is RecognitionEvent.Partial -> error("Expected final recognition result")
                        }
                    }
                } finally {
                    withContext(NonCancellable) { withTimeoutOrNull(1_000L) { session.cancel() } }
                }
            } ?: throw ExtensionUnavailableException()
        }

    // Match the host's translation target codes so speaking the target language
    // doesn't silently trigger a paid translation of the same text.
    private fun sourceTag(reported: String?) =
        reported?.substringBefore('-')?.lowercase()?.takeIf { tag ->
            tag.length in 2..3 && tag.all { it in 'a'..'z' }
        } ?: language ?: "und"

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
        val result = extensionCall {
            withTimeoutOrNull(timeoutMs) { engine.translate(request) } ?: throw ExtensionUnavailableException()
        }
        if (!result.targetLanguage.equals(target, ignoreCase = true) || result.text.isBlank()) {
            throw ExtensionUnavailableException()
        }
        return result.text
    }
}
