package io.pocketosc.translation

import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.LINE_LIMIT
import io.pocketosc.chat.chatLines
import java.util.regex.Pattern

internal enum class VoiceStreamPhase { WAITING, PARTIAL, REFINING, FINAL }

internal data class VoiceStreamView(
    val text: String = "",
    val phase: VoiceStreamPhase = VoiceStreamPhase.WAITING,
)

/** Split continuous audio into short contexts. Preserve the capture clock through every revision. */
internal class VoiceBlocks {
    private var nextId = 0L
    private var startedMs = 0L
    private val captureEnds = mutableListOf<Long>()
    private val lines = mutableListOf<TranslationLine>()

    fun willExceed(line: TranslationLine, endMs: Long): Boolean = lines.isNotEmpty() &&
        (endMs - startedMs > MAX_AUDIO_MS || lines.sumOf { it.text.length + 1 } + line.text.length > MAX_TEXT ||
            lines.size >= MAX_LINES)

    fun append(line: TranslationLine, startMs: Long, endMs: Long = startMs): Block {
        require(line.text.length <= MAX_TEXT)
        if (lines.isEmpty()) startedMs = startMs
        captureEnds += endMs
        lines += line
        return Block(nextId, lines.toList(), false, captureEnds.toList())
    }

    /** Split exceptional long ASR output without silently throwing away its suffix. */
    fun appendAll(line: TranslationLine, startMs: Long, endMs: Long): List<Block> {
        val chunks = chunks(line.text, MAX_TEXT)
        return buildList {
            for (chunk in chunks) {
                val part = line.copy(text = chunk)
                if (willExceed(part, endMs)) close()?.let(::add)
                add(append(part, startMs, endMs))
            }
        }
    }

    fun close(): Block? {
        if (lines.isEmpty()) return null
        val result = Block(nextId++, lines.toList(), true, captureEnds.toList())
        lines.clear()
        captureEnds.clear()
        return result
    }

    data class Block(
        val id: Long, val source: List<TranslationLine>, val closed: Boolean, val captureEnds: List<Long>,
    ) {
        val endMs: Long get() = captureEnds.last()

        fun context(skip: Int = 0): TranslationLine {
            val lines = source.drop(skip)
            return TranslationLine(
                lines.first().language.takeIf { candidate -> lines.all { it.language.equals(candidate, true) } } ?: "und",
                lines.map { it.text }.reduce(::joinSpeech),
            )
        }
    }

    companion object {
        const val MAX_AUDIO_MS = 10_000L
        const val MAX_TEXT = 360
        private const val MAX_LINES = 12
    }
}

/** Evict whole old sentences. If one sentence exceeds the window, retain its latest graphemes. */
internal class RollingVoiceCaption(private val options: TranslationOptions) {
    private data class Text(val block: Long, val sentence: String)

    private val lines = ArrayDeque<Text>()
    val text: String get() = lines.joinToString("\n") { it.sentence }

    fun update(block: Long, sentences: List<TranslatedSentence>) {
        replace(block, format(sentences))
    }

    /** Pure formatting can run alongside capture. Only replace() touches the rolling window. */
    fun format(sentences: List<TranslatedSentence>): List<String> =
        sentences.flatMap { sentence ->
            val localized = buildList {
                if (options.showOriginal) add(sentence.source)
                addAll(sentence.translations)
            }
            // Keep each sentence and its language lines together when all lines fit.
            val split = localized.map { (language, text) ->
                val label = if (options.labels) language.uppercase() + " " else ""
                val clean = PagePlanner.normalize(text)
                splitSentences(clean).ifEmpty { listOf(clean) }.map { label + it }
            }
            if (split.size == 1) split.single()
            else if (split.all { it.size == 1 }) listOf(split.joinToString("\n") { it.single() })
            else split.flatten()
        }.filter(String::isNotBlank)

    fun replace(block: Long, rows: List<String>) {
        if (rows.isEmpty()) return
        val before = lines.filter { it.block < block }
        val after = lines.filter { it.block > block }
        lines.clear()
        lines.addAll(before)
        for (row in rows) lines.addLast(Text(block, tail(row)))
        lines.addAll(after)
        while (lines.size > 1 && (text.length > CHAT_LIMIT || chatLines(text) > LINE_LIMIT)) lines.removeFirst()
    }

    fun clear() { lines.clear() }

    private fun tail(text: String): String {
        if (text.length <= CHAT_LIMIT && chatLines(text) <= LINE_LIMIT) return text
        val lines = text.lines().takeLast(LINE_LIMIT).joinToString("\n")
        if (lines.length <= CHAT_LIMIT) return lines
        val matcher = grapheme.matcher(lines)
        val earliest = lines.length - (CHAT_LIMIT - 1)
        while (matcher.find()) if (matcher.start() >= earliest) return "…" + lines.substring(matcher.start())
        return "…"
    }
}

private val grapheme = Pattern.compile("\\X")

private fun chunks(text: String, units: Int): List<String> {
    if (text.length <= units) return listOf(text)
    val matcher = grapheme.matcher(text)
    val result = mutableListOf<String>()
    var start = 0
    while (matcher.find()) {
        if (matcher.end() - matcher.start() > units) return emptyList()
        if (matcher.end() - start > units) {
            result += text.substring(start, matcher.start())
            start = matcher.start()
        }
    }
    if (start < text.length) result += text.substring(start)
    return result
}
