package io.pocketfbt.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal fun interface Recognizer {
    suspend fun recognize(segment: AudioSegment): TranslationLine
}

internal fun interface Translator {
    suspend fun translate(source: TranslationLine, target: String): String
}

internal data class TranslationOptions(
    val targets: List<String> = listOf("en"),
    val showOriginal: Boolean = false,
    val labels: Boolean = false,
) {
    init {
        require(targets.isNotEmpty() && targets.none { it.isBlank() })
        require(targets.distinctBy { it.lowercase() }.size == targets.size)
    }
}

internal data class SentenceResult(val sentence: TranslatedSentence, val missing: List<String>)

/** A bounded, already captured turn for local preview. Each invocation owns all child jobs.
 * No network or OSC side effects here; replacing a preview cancels the whole invocation. */
internal class TranslationBatch(
    private val recognizer: Recognizer,
    private val translator: Translator,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val timeoutMs: Long = 5_000,
) {
    suspend fun preview(segments: List<AudioSegment>, options: TranslationOptions): List<SentenceResult> = coroutineScope {
        val first = segments.firstOrNull() ?: return@coroutineScope emptyList()
        require(segments.all { it.generation == first.generation && it.turnId == first.turnId })
        require(segments.sumOf { it.pcm.size.toLong() } <= 16L * 16_000)
        val assembler = SentenceAssembler()
        val slots = Semaphore(2)
        var language: String? = null
        val pending = mutableListOf<kotlinx.coroutines.Deferred<SentenceResult>>()
        fun submit(parts: List<String>) {
            for (part in parts) {
                val source = TranslationLine(checkNotNull(language), part)
                val targets = options.targets.filterNot { it.equals(source.language, true) }
                pending += async {
                    val lines = targets.map { target ->
                        async {
                            // The queue wait is part of the deadline, not extra time per language.
                            withTimeoutOrNull(timeoutMs) {
                                slots.withPermit {
                                    ensureActive()
                                    try {
                                        val text = translator.translate(source, target)
                                        if (text.isBlank()) null else TranslationLine(target, text)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        null // Individual language failure; do not expose provider error bodies.
                                    }
                                }
                            }
                        }
                    }.awaitAll().filterNotNull()
                    SentenceResult(TranslatedSentence(source, lines), targets - lines.map { it.language }.toSet())
                }
            }
        }
        for (segment in segments) {
            currentCoroutineContext().ensureActive()
            val transcript = withTimeoutOrNull(timeoutMs) { recognizer.recognize(segment) }
                ?: error("语音识别超时")
            require(transcript.language.isNotBlank())
            if (!transcript.language.equals(language, true)) submit(assembler.flush())
            language = transcript.language
            submit(assembler.accept(transcript.text, nowMs(), segment.overlapMs > 0))
        }
        submit(assembler.flush())
        pending.awaitAll() // Preserve source order even if the second sentence finishes first.
    }
}
