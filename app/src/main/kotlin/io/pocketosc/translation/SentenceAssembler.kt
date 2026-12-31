package io.pocketosc.translation

/** One ordered stream of final ASR segments. Feed all events serially using the same monotonic clock. */
internal class SentenceAssembler {
    private data class Pending(val text: String, val sinceMs: Long, val followingStarted: Boolean = false)

    private var pending: Pending? = null
    private var previousTail = ""
    val awaitingFragment get() = pending != null

    /** [overlapsPrevious] is audio provenance, not a guess based on similar transcripts. */
    fun accept(text: String, nowMs: Long, overlapsPrevious: Boolean = false): List<String> {
        val stable = tick(nowMs).toMutableList()
        val clean = cleanTranscript(text)
        val fresh = if (overlapsPrevious) removeOverlap(previousTail, clean) else clean
        // Keep one extra character for the left word boundary. Never look past an empty segment.
        previousTail = clean.takeLast(MAX_OVERLAP + 1)
        val sentences = splitSentences(fresh)
        val waiting = pending
        if (sentences.isEmpty()) {
            if (waiting?.followingStarted == true) stable.addAll(release())
            return stable
        }

        pending = null
        for ((index, sentence) in sentences.withIndex()) {
            when {
                // A joined sentence is final even if the second segment also trails off.
                index == 0 && waiting != null -> stable.add(joinSpeech(waiting.text, sentence))
                index == sentences.lastIndex && isFragment(sentence) -> pending = Pending(sentence, nowMs)
                else -> stable.add(sentence)
            }
        }
        return stable
    }

    /** Optional VAD event within 350 ms. Only the first onset can reserve the next result. */
    fun onSpeechStart(nowMs: Long): List<String> {
        val stable = tick(nowMs)
        val waiting = pending
        if (waiting != null && !waiting.followingStarted) pending = Pending(waiting.text, nowMs, true)
        return stable
    }

    /** Drive this during silence too; there is no internal timer. */
    fun tick(nowMs: Long): List<String> {
        val waiting = pending ?: return emptyList()
        val limit = if (waiting.followingStarted) FOLLOWING_RESULT_MS else FRAGMENT_WAIT_MS
        return if (nowMs - waiting.sinceMs >= limit) release() else emptyList()
    }

    /** Seal a speech boundary or a gap in recognition. On cancellation discard the instance instead. */
    fun flush(): List<String> {
        previousTail = ""
        return release()
    }

    private fun release(): List<String> {
        val waiting = pending ?: return emptyList()
        pending = null
        return listOf(waiting.text)
    }
}

private const val FRAGMENT_WAIT_MS = 350L
private const val FOLLOWING_RESULT_MS = 8_000L + 5_000L // One segment plus one ASR timeout.
private const val MAX_OVERLAP = 16

// Strip only protocol tokens and labelled sound events, never arbitrary bracketed names or spoken words.
private const val SOUND = "(?:music|bgm|background[ _]music|noise|background[ _]noise|silence|blank_audio|" +
    "no[ _]?speech|laughter|applause|cry|cough|sneeze|breath|音乐|音楽|背景音乐|噪声|噪音|杂音|静音|笑声|掌声)"
private const val SENSE_VOICE = "zh|en|yue|ja|ko|speech|speech_noise|sing|gbg|withitn|woitn|event_unk|emo_unknown|" +
    "neutral|happy|sad|angry|disgusted|fearful|surprised|nospeech|bgm|applause|laughter|cry|sneeze|breath|cough"
private val senseVoiceAnnotation = Regex("""<\|(?:$SENSE_VOICE)\|>""", RegexOption.IGNORE_CASE)
private val asrAnnotation = Regex(
    """<\|(?:$SENSE_VOICE|other|im_end|endoftext|""" +
        """startoftranscript|transcribe|notimestamps|$SOUND)\|>|""" +
        """\[$SOUND\]|【$SOUND】|\($SOUND\)|（$SOUND）|<$SOUND>""",
    RegexOption.IGNORE_CASE
)
private val asrHeader = Regex("""^(?:language +[a-z -]{1,40})?<asr_text>""", RegexOption.IGNORE_CASE)

internal fun cleanTranscript(text: String): String =
    asrHeader.replaceFirst(removeAnnotations(text, asrAnnotation), "").trimStart()

/** Online results must still reject control tokens used by local decoder protocols. */
internal fun cleanSenseVoice(text: String) = removeAnnotations(text, senseVoiceAnnotation)

private fun removeAnnotations(text: String, annotations: Regex): String = buildString {
    var start = 0
    for (tag in annotations.findAll(text)) {
        appendRange(text, start, tag.range.first)
        start = tag.range.last + 1
        // Don't leave a double space in "go [noise] now" or join "go[noise]now".
        if (lastOrNull() == ' ') {
            while (text.getOrNull(start) == ' ') start++
        } else if (lastOrNull()?.isNamePart() == true && text.getOrNull(start)?.isNamePart() == true) {
            append(' ')
        }
    }
    appendRange(text, start, text.length)
}.trim()

private const val STOPS = ".!?。．！？｡…؟।"
private const val CLOSERS = "\"'”’»」』）】》〉)]}"
private val address = Regex(
    """(?:https?://|vrchat://|www\.|\.[a-z]{2,24}(?=[:/?#]))[^\s<>"“”「」『』，。！？、；（）【】《》…]+""" +
        """|[@＠][\p{L}\p{N}_.-]+""",
    RegexOption.IGNORE_CASE
)
private val abbreviations = setOf("mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "fig", "ph.d")
private val initials = Regex("""(?:[a-z]\.)+[a-z]""")

internal fun String.hasSpeech() = indices.any { Character.isLetterOrDigit(codePointAt(it)) }

internal fun splitSentences(text: String): List<String> {
    // A query can itself contain sentence punctuation. Trailing punctuation belongs to the sentence.
    val inAddress = BooleanArray(text.length)
    for (match in address.findAll(text)) {
        var end = match.range.last + 1
        while (end > match.range.first && (text[end - 1] in STOPS || text[end - 1] in CLOSERS)) end--
        inAddress.fill(true, match.range.first, end)
    }

    val sentences = mutableListOf<String>()
    var start = 0
    fun finish(end: Int) {
        val part = text.substring(start, end).trim()
        if (part.hasSpeech()) sentences.add(part)
        start = end
    }

    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c == '\n' || c == '\r' -> {
                i++
                finish(i)
            }
            inAddress[i] || c !in STOPS -> i++
            c in ".．" && (i == 0 || !inAddress[i - 1]) && internalPeriod(text, i) -> i++
            else -> {
                while (i < text.length && text[i] in STOPS) i++
                while (i < text.length && text[i] in CLOSERS) i++
                finish(i)
            }
        }
    }
    finish(text.length)
    return sentences
}

private fun Char.isLatinLetter() = this in 'a'..'z' || this in 'A'..'Z'
private fun Char.isNamePart() = isLatinLetter() || isDigit() || this == '_'

private fun internalPeriod(text: String, index: Int): Boolean {
    val before = text.getOrNull(index - 1) ?: ' '
    val after = text.getOrNull(index + 1) ?: ' '
    if (before.isNamePart() && after.isNamePart()) return true // 3.14, v1.2, alice.smith, example.org
    if (after.isDigit() && (before.isWhitespace() || before in "+-")) return true
    if (!before.isLatinLetter() || after in STOPS || after in CLOSERS) return false

    var start = index - 1
    while (start > 0 && index - start < 16 && (text[start - 1].isLatinLetter() || text[start - 1] == '.')) start--
    val word = text.substring(start, index).lowercase()
    var next = index + 1
    while (next < text.length && text[next].isWhitespace()) next++
    val following = text.getOrNull(next) ?: ' '
    return when (word) {
        "no" -> following.isDigit()
        "etc", "a.m", "p.m" -> !following.isUpperCase()
        else -> word in abbreviations || initials.matches(word) ||
            (word.length == 1 && before.isUpperCase() && following.isUpperCase())
    }
}

// Short does not mean incomplete: unpunctuated answers like 嗯, 走, 好 and No are final.
private val unfinished = Regex(
    """(?:如果|要是|因为|虽然|只要|除非)(?:[我你他她它]们?|大家)?|但是|然后|可是|所以|我想|我觉得|""" +
        """(?:if|when|because|unless)(?: (?:i|you|we|he|she|they|it))?|but|and|i want to|もし|もしも""",
    RegexOption.IGNORE_CASE
)

private fun isFragment(text: String) = text.length <= 24 &&
    (text.last() in ",，、:：—…" || text.endsWith("...") || unfinished.matches(text))

private fun Char.isHanOrKana() = this in '\u3400'..'\u9fff' || this in '\u3041'..'\u30ff'

internal fun joinSpeech(left: String, right: String): String {
    val tight = left.lastOrNull { it.isLetterOrDigit() }?.isHanOrKana() == true ||
        right.first().isHanOrKana() || right.first() in ",，、:："
    return if (tight) left + right else "$left $right"
}

private fun Char.isSeparator() = isWhitespace() || this in ",，、"

/** No timestamps: only exact, local matches. Prefer a repeat to losing a number, word fragment or reply. */
internal fun removeOverlap(previous: String, current: String): String {
    val max = minOf(previous.length, current.length, MAX_OVERLAP)
    val size = (max downTo 3).firstOrNull {
        previous.regionMatches(previous.length - it, current, 0, it)
    } ?: return current

    val rest = current.drop(size).trimStart { it.isSeparator() }
    if (rest.isEmpty() || rest.first() in STOPS || !rest.hasSpeech()) return current
    val shared = current.take(size)
    val before = previous.getOrNull(previous.length - size - 1) ?: ' '
    if (shared.all { it.isHanOrKana() }) {
        return if (before !in "@＠" && size <= 8 && shared.toSet().size >= 3) rest else current
    }

    if (size < 6 || !before.isSeparator() || !current[size].isSeparator()) return current
    val words = shared.lowercase().split(' ')
    return if (words.distinct().size >= 2 && words.all { it.isNotEmpty() && it.all(Char::isLatinLetter) }) {
        rest
    } else current
}
