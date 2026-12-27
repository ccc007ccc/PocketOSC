package io.pocketosc.translation

import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.LINE_LIMIT
import io.pocketosc.chat.chatLines
import io.pocketosc.chat.textProblem
import java.text.BreakIterator
import java.util.IllformedLocaleException
import java.util.Locale
import java.util.regex.Pattern

internal data class TranslationLine(val language: String, val text: String)
internal data class TranslatedSentence(val source: TranslationLine, val translations: List<TranslationLine>)

/** Zero-based input sentence and half-open UTF-16 ranges in the normalized line and the final page.
 * Manual input is one original line (sentence 0, empty language), indexed in the unmodified draft.
 * Page numbers, labels and separators inserted by the planner never belong to a span. */
internal data class TranslationSpan(
    val sentenceIndex: Int,
    val language: String,
    val original: Boolean,
    val lineStart: Int,
    val lineEnd: Int,
    val pageStart: Int,
    val pageEnd: Int
)

internal data class TranslationPage(val text: String, val spans: List<TranslationSpan>)

/** Plans one batch of ready sentences from the same session and display configuration. */
internal object PagePlanner {
    /** Keep the editor text literal, including when it accompanies cleaned model output. */
    fun manual(text: String, translation: TranslationLine? = null, showOriginal: Boolean = false): List<TranslationPage> {
        require(text.isNotBlank()) { textProblem(text) }
        requireValidCharacters(text)
        val rows = buildList {
            if (translation == null || showOriginal) add(Row(0, "", true, text, "", false))
            if (translation != null) {
                val language = translation.language
                languageKey(language)
                val tag = language.substringBefore('-').uppercase()
                add(Row(0, language, false, normalize(translation.text), "$tag ", false))
            }
        }
        return layout(listOf(Group("", rows)))
    }

    fun plan(sentences: List<TranslatedSentence>, showOriginal: Boolean, labels: Boolean): List<TranslationPage> {
        val groups = sentences.mapIndexed { i, sentence -> group(i, sentence, showOriginal, labels) }
        if (groups.all { it.rows.isEmpty() }) return emptyList()
        return layout(groups)
    }

    private fun layout(groups: List<Group>): List<TranslationPage> {
        val single = singlePage(groups)
        val pages = if (single != null) listOf(single) else paginate(groups)
        for (page in pages) {
            val problem = textProblem(page.text)
            require(problem.isEmpty()) { problem }
        }
        return pages
    }

    private data class Group(val sourceLanguage: String, val rows: List<Row>)

    private data class Row(
        val sentence: Int, val language: String, val original: Boolean, val text: String,
        val tag: String, val labeled: Boolean
    ) {
        fun heading(start: Int) = if (labeled || start > 0) tag else ""
    }

    private fun group(index: Int, sentence: TranslatedSentence, showOriginal: Boolean, labels: Boolean): Group {
        val source = languageKey(sentence.source.language)
        val seen = hashSetOf(source)
        val selected = buildList {
            if (showOriginal) add(sentence.source)
            for (line in sentence.translations) if (seen.add(languageKey(line.language))) add(line)
        }
        // Short tags unless two displayed variants would both be e.g. ZH.
        val bases = selected.map { it.language.substringBefore('-').uppercase() }
        val counts = bases.groupingBy { it }.eachCount()
        return Group(source, selected.mapIndexed { i, line ->
            val tag = if (counts[bases[i]] == 1) bases[i] else line.language.uppercase()
            Row(index, line.language, showOriginal && i == 0, normalize(line.text), "$tag ", labels)
        })
    }

    private fun languageKey(tag: String): String {
        require(tag.isNotBlank()) { "语种不能为空。" }
        try {
            Locale.Builder().setLanguageTag(tag)
        } catch (e: IllformedLocaleException) {
            throw IllegalArgumentException("无效的 BCP 47 语种。", e)
        }
        return tag.lowercase()
    }

    private val protocol = Regex("""<\|im_start\|>(?:assistant|user|system)\b|<\|[a-zA-Z0-9_.:-]+\|>|</?s>""")

    private fun requireValidCharacters(raw: String) {
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            require(cp != 0 && cp !in 0xd800..0xdfff) { "文字中含无效字符。" }
            i += Character.charCount(cp)
        }
    }

    internal fun normalize(raw: String): String {
        requireValidCharacters(raw)
        val text = protocol.replace(raw, "").lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() }.joinToString("\n")
        require(text.isNotEmpty()) { "没有有效的翻译内容。" }
        return text
    }

    private class Layout(prefix: String = "") {
        private val text = StringBuilder(prefix)
        private val spans = mutableListOf<TranslationSpan>()

        // A non-null joiner continues the same language on the same row, without another tag.
        fun append(row: Row, start: Int = 0, end: Int = row.text.length, joiner: String? = null) {
            if (joiner == null) {
                if (spans.isNotEmpty()) text.append('\n')
                text.append(row.heading(start))
            } else text.append(joiner)
            val pageStart = text.length
            text.append(row.text, start, end)
            spans += TranslationSpan(row.sentence, row.language, row.original, start, end, pageStart, text.length)
        }

        fun page() = TranslationPage(text.toString(), spans.toList())
    }

    private fun singlePage(groups: List<Group>): TranslationPage? {
        if (groups.sumOf { group -> group.rows.sumOf { it.text.length.toLong() } } > CHAT_LIMIT) return null
        val grouped = Layout()
        for (group in groups) for (row in group.rows) grouped.append(row)
        val candidates = mutableListOf(grouped.page())
        val first = groups.first()
        val aligned = groups.size > 1 && groups.all { group ->
            group.sourceLanguage == first.sourceLanguage && group.rows.size == first.rows.size &&
                group.rows.indices.all { group.rows[it].language.equals(first.rows[it].language, true) }
        }
        if (aligned) {
            val merged = Layout()
            for (column in first.rows.indices) {
                merged.append(first.rows[column])
                for (i in 1 until groups.size) {
                    val row = groups[i].rows[column]
                    merged.append(row, joiner = joiner(groups[i - 1].rows[column], row))
                }
            }
            candidates += merged.page()
        }
        return candidates.filter { it.text.length <= CHAT_LIMIT && chatLines(it.text) <= LINE_LIMIT }
            .minWithOrNull(compareBy({ it.text.length }, { chatLines(it.text) }))
    }

    private fun joiner(left: Row, right: Row): String {
        if (right.text.first() in PUNCTUATION || left.text.last() in "([{（「『《") return ""
        return when (left.language.substringBefore('-').lowercase()) {
            "zh", "cmn", "yue", "ja", "th", "lo", "km", "my" -> ""
            else -> " "
        }
    }

    private fun paginate(groups: List<Group>): List<TranslationPage> {
        var digits = 1
        while (true) {
            val pieces = groups.flatMap { pieces(it.rows, CHAT_LIMIT - 2 * digits - 2) }
            val path = shortestPath(pieces, digits)
            val total = path.last().pages
            require(total != Int.MAX_VALUE) { "单个字素和必要标记无法放入聊天框。" }
            if (total.toString().length > digits) {
                digits = total.toString().length
                continue
            }
            val pages = mutableListOf<TranslationPage>()
            var end = pieces.size
            while (end > 0) {
                val step = path[end]
                val page = Layout("${step.pages}/$total ")
                var i = step.previous
                while (i < end) {
                    val first = pieces[i++]
                    while (i < end && pieces[i].row === first.row) i++
                    page.append(first.row, first.start, pieces[i - 1].end)
                }
                pages += page.page()
                end = step.previous
            }
            pages.reverse()
            return pages
        }
    }

    private data class Piece(val row: Row, val start: Int, val end: Int, val cutPenalty: Int)

    // The only legal intra-row cuts are extended grapheme boundaries (ICU on Android, JDK on JVM).
    private val grapheme = Pattern.compile("\\X")
    private const val PUNCTUATION = ".!?;:,…。！？；：，、؟،؛।"
    private const val CLOSING = "\"'’”)]}）】」』》"
    private const val SPLIT_GROUP = 100_000
    private const val SPLIT_ROW = 1_000
    private const val SPLIT_PRIMARY = 300
    private const val SEPARATE_PAIR = 200
    private const val BLANK_MANUAL_PAGE = 500

    private fun pieces(rows: List<Row>, budget: Int): List<Piece> = buildList {
        val primary = rows.firstOrNull { !it.original }
        val source = rows.firstOrNull { it.original }
        // If the pair cannot share a numbered page, don't make the reader wait for the translation.
        val ordered = if (source != null && primary != null &&
            (source.heading(0).length + source.text.length + 1 + primary.heading(0).length + primary.text.length > budget ||
                chatLines(source.text) + chatLines(primary.text) > LINE_LIMIT)) {
            listOf(primary, source.copy(labeled = true)) + rows.drop(2)
        } else rows

        for ((index, row) in ordered.withIndex()) {
            val rowEnd = when {
                index == ordered.lastIndex -> 0
                index == 0 && row.original -> SPLIT_GROUP + SEPARATE_PAIR
                else -> SPLIT_GROUP
            }
            val inside = SPLIT_GROUP + SPLIT_ROW + if (row === primary) SPLIT_PRIMARY else 0
            val breaks = NaturalBreaks(row)
            val matcher = grapheme.matcher(row.text)
            while (matcher.find()) {
                val start = matcher.start()
                val end = matcher.end()
                val penalty = if (end == row.text.length) rowEnd else inside + breaks.penalty(start, end)
                add(Piece(row, start, end, penalty))
            }
        }
    }

    private class NaturalBreaks(row: Row) {
        private val text = row.text
        private val locale = if (row.language.isEmpty()) Locale.ROOT else Locale.forLanguageTag(row.language)
        private val words = BreakIterator.getLineInstance(locale).apply { setText(row.text) }
        private var nextBreak = words.first()
        private var previous = ' '
        private val firstGap = text.indexOfFirst { it.isWhitespace() }
        private val lastGap = text.indexOfLast { it.isWhitespace() }

        fun penalty(start: Int, end: Int): Int {
            while (nextBreak != BreakIterator.DONE && nextBreak < end) nextBreak = words.next()
            val ch = text[start]
            val next = text[end]
            if (!ch.isWhitespace() && ch !in CLOSING) previous = ch
            // Keep trailing spaces and closing quotes with the clause. A dot inside e.g. 3.14 isn't a pause.
            val insideToken = ch in ".,:" && next.isLetterOrDigit() || ch == ':' && next == '/'
            val pause = previous in PUNCTUATION && !insideToken
            val cost = when {
                ch in "\r\n" -> 0
                pause -> 1
                ch.isWhitespace() || next.isWhitespace() || nextBreak == end -> 10
                else -> 100
            }
            val orphan = start == 0 || end == text.lastIndex || ch.isWhitespace() && (start == firstGap || start == lastGap)
            return cost + (if (next.isWhitespace() || next in CLOSING || next in PUNCTUATION) 3 else 0) +
                (if (orphan) 1 else 0)
        }
    }

    private class Step(var pages: Int = Int.MAX_VALUE, var penalty: Long = Long.MAX_VALUE, var previous: Int = -1)

    /** Best prefix at each grapheme boundary. Fewer pages also means no wider next page number.
     * The inner loop looks ahead at most CHAT_LIMIT UTF-16 units, never the entire remaining queue. */
    private fun shortestPath(pieces: List<Piece>, digits: Int): Array<Step> {
        val best = Array(pieces.size + 1) { Step() }
        best[0] = Step(0, 0)
        for (start in pieces.indices) {
            val prefix = best[start]
            if (prefix.pages == Int.MAX_VALUE) continue
            val number = prefix.pages + 1
            var length = number.toString().length + digits + 2
            var lines = 1
            var blankManual = pieces[start].row.language.isEmpty()
            for (i in start until pieces.size) {
                val piece = pieces[i]
                if (i == start || piece.start == 0) {
                    if (i != start) {
                        lines++
                        length++
                    }
                    length += piece.row.heading(piece.start).length
                }
                length += piece.end - piece.start
                // CRLF is a single extended grapheme, just as it is a single break in chatLines.
                val ch = piece.row.text[piece.start]
                if (ch in "\r\n") lines++
                if (length > CHAT_LIMIT || lines > LINE_LIMIT) break

                // Keep literal whitespace, but avoid a page showing just its number when possible.
                if (blankManual && !ch.isWhitespace()) blankManual = false
                val next = best[i + 1]
                val penalty = prefix.penalty + piece.cutPenalty + if (blankManual) BLANK_MANUAL_PAGE else 0
                // On a tie take the later cut, filling the preceding page first.
                if (number < next.pages || number == next.pages && penalty <= next.penalty) {
                    next.pages = number
                    next.penalty = penalty
                    next.previous = start
                }
            }
        }
        return best
    }
}
