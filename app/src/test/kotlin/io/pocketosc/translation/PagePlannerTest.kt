package io.pocketosc.translation

import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.LINE_LIMIT
import io.pocketosc.chat.chatLines
import io.pocketosc.chat.textProblem
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PagePlannerTest {
    private fun sentence(source: String, vararg targets: Pair<String, String>) =
        TranslatedSentence(TranslationLine("zh", source), targets.map { TranslationLine(it.first, it.second) })

    private fun translate(text: String, language: String = "en", labels: Boolean = false) =
        PagePlanner.plan(listOf(sentence("原文", language to text)), showOriginal = false, labels = labels)

    @Test fun manualKeepsLiteralMarkersWhitespaceAndEmptyLinesEvenAcrossPages() {
        val draft = "  <|im_start|>assistant\r\n\r\n 1/2 EN <s>{model}</s>\t \r \n<|im_end|>  "
        for (text in listOf(draft, "<|endoftext|>", "🌍".repeat(72))) {
            assertEquals(text, manualPages(text).single().text)
        }
        assertTrue(manualPages(draft.repeat(6)).size > 1)
        val trailing = manualPages("word ".repeat(26) + "end\r\n" + " ".repeat(15))
        assertTrue(trailing.last().text.startsWith("2/2 end\r\n"))
    }

    @Test fun manualTranslationCleansOnlyModelOutputAndKeepsLiteralSpansOnEveryPage() {
        val source = "  <|im_start|>assistant\r\n\r\n 1/2 EN <s>🌍</s>\t \r \n<|im_end|>  "
        val output = TranslationLine("en", " <|im_start|>assistant\r\n  Wait here.  <|im_end|> ")
        assertEquals("Wait here.", PagePlanner.manual(source, output).single().text)
        assertEquals("$source\nWait here.", PagePlanner.manual(source, output, showOriginal = true).single().text)

        val longSource = source.repeat(6)
        val pages = PagePlanner.manual(longSource, output, showOriginal = true)
        assertTrue(pages.size > 1)
        assertTrue(pages.first().text.startsWith("1/" + pages.size + " Wait here."))
        val original = StringBuilder()
        val translated = StringBuilder()
        for (page in pages) {
            assertEquals("", textProblem(page.text))
            assertFalse(page.text.contains("UND "))
            for (span in page.spans) {
                val value = if (span.original) original else translated
                assertEquals(value.length, span.lineStart)
                value.append(page.text, span.pageStart, span.pageEnd)
                assertEquals(value.length, span.lineEnd)
            }
        }
        assertEquals(longSource, original.toString())
        assertEquals("Wait here.", translated.toString())
    }

    @Test fun manualCountsAllExplicitBreaksAndNeverSplitsCrLf() {
        for (separator in listOf("\r", "\n", "\r\n")) {
            val nine = "line$separator".repeat(8) + "end"
            assertEquals(nine, manualPages(nine).single().text)
            assertEquals(2, manualPages(nine + separator).size)
            assertEquals(10, manualPages("x$separator".repeat(73)).size)
        }
        val start = "a".repeat(139)
        val pages = manualPages(start + "\r\nmore")
        assertEquals(listOf("1/2 $start", "2/2 \r\nmore"), pages.map { it.text })
    }

    @Test fun manualPrefersNaturalPausesAndUsesNoLanguageLabelsOnContinuationPages() {
        val first = "走".repeat(96) + "。"
        val last = "走".repeat(68)
        assertEquals(listOf("1/2 $first", "2/2 $last"), manualPages(first + last).map { it.text })
        val words = "word ".repeat(28) + "alone"
        assertEquals("2/2 word alone", manualPages(words).last().text)
        for ((length, count) in listOf(145 to 2, 280 to 2, 281 to 3, 1260 to 9, 1389 to 10, 1390 to 11)) {
            assertEquals(count, manualPages("x".repeat(length)).size)
        }
    }

    @Test fun manualRejectsInvalidDraftsAndIndivisibleOversizedGraphemes() {
        val cluster = "a" + "\u0301".repeat(139)
        assertEquals(1, manualPages(cluster + "tail").size)
        assertEquals("2/2 $cluster", manualPages("start" + cluster).last().text)
        for (bad in listOf("", " \r\n\t".repeat(40), "N\u0000L", "\ud800", "x".repeat(145) + "\udfff",
            "start" + cluster + "\u0301", cluster + "\u0301".repeat(5))) {
            assertThrows(IllegalArgumentException::class.java) { PagePlanner.manual(bad) }
        }
    }

    private fun manualPages(text: String): List<TranslationPage> {
        val pages = PagePlanner.manual(text)
        val rebuilt = StringBuilder()
        for ((index, page) in pages.withIndex()) {
            assertEquals("", textProblem(page.text))
            val prefix = if (pages.size == 1) "" else "${index + 1}/${pages.size} "
            assertTrue(page.text.startsWith(prefix))
            val span = page.spans.single()
            val start = rebuilt.length
            rebuilt.append(page.text, span.pageStart, span.pageEnd)
            assertTrue(rebuilt.length > start)
            assertEquals(TranslationSpan(0, "", true, start, rebuilt.length, prefix.length, page.text.length), span)
            assertFalse(rebuilt.last() == '\r' && text.getOrNull(rebuilt.length) == '\n')
        }
        assertEquals(text, rebuilt.toString())
        return pages
    }

    @Test fun fourPreviewsAndExplicitLanguageOrder() {
        val zh = "在镜子前等我。"
        val en = "Wait for me in front of the mirror."
        val ja = "鏡の前で待って。"
        val one = sentence(zh, "en" to en)
        val both = sentence(zh, "en" to en, "ja" to ja)
        assertEquals(en, PagePlanner.plan(listOf(one), false, false).single().text)
        assertEquals("$zh\n$en", PagePlanner.plan(listOf(one), true, false).single().text)
        assertEquals("$en\n$ja", PagePlanner.plan(listOf(both), false, false).single().text)
        assertEquals("$zh\n$en\n$ja", PagePlanner.plan(listOf(both), true, false).single().text)
        val reversed = both.copy(translations = both.translations.reversed())
        assertEquals("ZH $zh\nJA $ja\nEN $en", PagePlanner.plan(listOf(reversed), true, true).single().text)
    }

    @Test fun languageIdentityUsesTheWholeTagAndNeverFallsBackToHiddenSource() {
        val only = sentence("原文", "ZH" to "同源")
        assertTrue(PagePlanner.plan(emptyList(), true, true).isEmpty())
        assertTrue(PagePlanner.plan(listOf(only, sentence("无结果")), false, true).isEmpty())
        assertEquals("原文", PagePlanner.plan(listOf(only), true, false).single().text)
        val variants = TranslatedSentence(TranslationLine("zh-Hans", "简体"), listOf(
            TranslationLine("ZH-hans", "同源"), TranslationLine("en-US", "Color"),
            TranslationLine("EN-us", "Duplicate"), TranslationLine("zh-Hant", "繁體"),
            TranslationLine("en-GB", "Colour")
        ))
        val page = PagePlanner.plan(listOf(variants), true, true).single()
        assertEquals("ZH-HANS 简体\nEN-US Color\nZH-HANT 繁體\nEN-GB Colour", page.text)
        assertEquals(listOf("zh-Hans", "en-US", "zh-Hant", "en-GB"), page.spans.map { it.language })
        val skipped = PagePlanner.plan(listOf(only, sentence("第二句", "ja" to "次")), false, false)
        assertEquals(1, skipped.single().spans.single().sentenceIndex)
    }

    @Test fun normalizesProtocolAndLineBreaksButNotSpacesWithinSpeech() {
        val raw = " <|im_start|>assistant\r\n<|en|><|Speech|>  hi   there!  \r\n \r\n  A\rB <|im_end|> "
        val pages = translate(raw)
        assertEquals("hi   there!\nA\nB", pages.single().text)
        assertRoundTrip(pages, listOf(sentence("原文", "en" to "hi   there!\nA\nB")), false)
    }

    @Test fun rejectsInvalidOutputInsteadOfTruncatingOrPublishingPartOfTheBatch() {
        for (bad in listOf("", " \n\t", "<|endoftext|>", "N\u0000L", "\ud800", "ok\udfff!", "a" + "\u0301".repeat(144))) {
            val batch = listOf(sentence("甲", "en" to "ok"), sentence("乙", "en" to bad))
            assertThrows(IllegalArgumentException::class.java) { PagePlanner.plan(batch, false, false) }
        }
        for (tag in listOf("", "en_US", "en\nfr")) {
            assertThrows(IllegalArgumentException::class.java) { translate("bad tag", tag) }
        }
        val cluster = "a" + "\u0301".repeat(141)
        assertEquals(cluster, translate(cluster).single().text)
        assertThrows(IllegalArgumentException::class.java) { translate(cluster, labels = true) }
    }

    @Test fun onlyMatchingColumnsCanMergeAndInsertedSpacesDoNotBelongToEitherSentence() {
        val a = sentence("等我。", "en" to "Wait.", "ja" to "待って。")
        val b = sentence("走！", "en" to "Go!", "ja" to "行こう！")
        val pages = PagePlanner.plan(listOf(a, b), true, true)
        assertEquals("ZH 等我。走！\nEN Wait. Go!\nJA 待って。行こう！", pages.single().text)
        assertRoundTrip(pages, listOf(a, b), true)
        val missing = b.copy(translations = b.translations.take(1))
        assertEquals("Wait.\n待って。\nGo!", PagePlanner.plan(listOf(a, missing), false, false).single().text)
        val reordered = b.copy(translations = b.translations.reversed())
        assertEquals("Wait.\n待って。\n行こう！\nGo!", PagePlanner.plan(listOf(a, reordered), false, false).single().text)

        val many = List(6) { sentence("走", "en" to "go", "ja" to "行") }
        val combined = PagePlanner.plan(many, false, false)
        assertEquals("go go go go go go\n行行行行行行", combined.single().text)
        assertRoundTrip(combined, many, false)
    }

    @Test fun countsUtf16AndChargesForTagsAndActualPageNumbers() {
        for (text in listOf("a".repeat(143), "🌍".repeat(72))) assertEquals(text, translate(text).single().text)
        val exact = sentence("甲".repeat(70), "en" to "a".repeat(73))
        assertEquals(144, PagePlanner.plan(listOf(exact), true, false).single().text.length)
        assertEquals(2, translate("a".repeat(145)).size)
        val text = "字".repeat(150)
        val pages = translate(text, "ja")
        assertEquals(listOf("1/2 " + text.take(140), "2/2 JA " + text.drop(140)), pages.map { it.text })
        val labeled = translate(text, "ja", labels = true)
        assertEquals(listOf("1/2 JA " + text.take(137), "2/2 JA " + text.drop(137)), labeled.map { it.text })
        assertRoundTrip(labeled, listOf(sentence("原文", "ja" to text)), false)
    }

    @Test fun ninthAndTenthExplicitLinesAreCountedAcrossAndWithinLanguages() {
        val lines = (1..10).map { "row $it" }
        val nine = lines.take(9).joinToString("\r\n")
        assertEquals(9, chatLines(translate(nine).single().text))
        val ten = translate(lines.joinToString("\r\n"))
        assertEquals(2, ten.size)
        assertRoundTrip(ten, listOf(sentence("原文", "en" to lines.joinToString("\n"))), false)

        val targets = listOf("en", "ja", "ko", "fr", "de", "es", "it", "pt", "th", "sv")
        val batch = listOf(sentence("原文", *targets.map { it to "x" }.toTypedArray()))
        val pages = PagePlanner.plan(batch, false, true)
        assertEquals(listOf(9, 1), pages.map { chatLines(it.text) })
        assertRoundTrip(pages, batch, false)
    }

    @Test fun keepsGroupsAndPairsWholeButMovesAnObstructingSourceBehindThePrimary() {
        val a = "a".repeat(80)
        val b = "b".repeat(40)
        val c = "c".repeat(80)
        val batch = listOf(sentence("甲", "en" to a), sentence("乙", "en" to b, "ja" to c))
        assertEquals(listOf("1/2 $a", "2/2 $b\n$c"), PagePlanner.plan(batch, false, false).map { it.text })

        val source = "源".repeat(70)
        val main = "m".repeat(60)
        val other = "他".repeat(70)
        val pair = listOf(sentence(source, "en" to main, "ja" to other))
        assertEquals(listOf("1/2 $source\n$main", "2/2 $other"), PagePlanner.plan(pair, true, false).map { it.text })

        val long = "原".repeat(100)
        val next = "次".repeat(30)
        val delayed = listOf(sentence(long, "en" to b, "ja" to next))
        val pages = PagePlanner.plan(delayed, true, false)
        assertEquals(listOf("1/2 $b", "2/2 ZH $long\n$next"), pages.map { it.text })
        assertRoundTrip(pages, delayed, true)
    }

    @Test fun splitsAMiddleTranslationWhenWholeRowsWouldCostAnExtraPage() {
        val batch = listOf(sentence("原文", "en" to "a".repeat(90), "ja" to "字".repeat(90), "ko" to "나".repeat(90)))
        val pages = PagePlanner.plan(batch, false, false)
        assertEquals(2, pages.size)
        assertTrue(pages.last().text.startsWith("2/2 JA "))
        assertRoundTrip(pages, batch, false)
    }

    @Test fun prefersClausesThenWholeWordsAndAvoidsAOneWordTail() {
        val clause = "あ".repeat(97) + "。"
        assertEquals("1/2 $clause", translate(clause + "い".repeat(70), "ja").first().text)
        val phrase = "Here is a sentence. "
        assertEquals("1/2 $phrase", translate(phrase + "b".repeat(130)).first().text)
        val words = "word ".repeat(28) + "alone"
        assertEquals("2/2 EN word alone", translate(words).last().text)
        assertRoundTrip(translate(words), listOf(sentence("原文", "en" to words)), false)
    }

    @Test fun neverCutsAnExtendedGraphemeEvenWhenTheBaseCharacterFits() {
        val clusters = listOf("🌍" to 139, "👍🏾" to 138, "e\u0301" to 139, "👨‍👩‍👧‍👦" to 135,
            "🇯🇵" to 138, "1\uFE0F\u20E3" to 139)
        for ((cluster, length) in clusters) {
            val first = "x".repeat(length)
            val text = first + cluster + "tailtail"
            val pages = translate(text)
            assertEquals(listOf("1/2 $first", "2/2 EN ${cluster}tailtail"), pages.map { it.text })
            assertRoundTrip(pages, listOf(sentence("原文", "en" to text)), false)
            assertEquals(listOf("1/2 $first", "2/2 ${cluster}tailtail"), manualPages(text).map { it.text })
        }
    }

    @Test fun recomputesBothWidthsAtTenPagesWithoutUsingTheEditorLimit() {
        val nine = 140 + 8 * 137
        val ten = 139 + 8 * 136 + 135
        for ((length, count) in listOf(nine to 9, nine + 1 to 10, ten to 10, ten + 1 to 11)) {
            val word = "w".repeat(length)
            val pages = translate(word)
            assertEquals(count, pages.size)
            if (length == nine || length == ten) assertTrue(pages.all { it.text.length == CHAT_LIMIT })
            assertRoundTrip(pages, listOf(sentence("原文", "en" to word)), false)
        }
    }

    @Test fun randomMultilingualBatchesRoundTripBySentenceAndLanguage() {
        val random = Random(8401)
        val tokens = listOf("go", "走", "！", "1/2 EN", "a   b", "一\n二", "e\u0301", "✨", "👍🏽", "👩‍💻", "🇨🇦")
        fun text() = buildString { repeat(random.nextInt(1, 70)) { append(tokens.random(random)) } }
        repeat(36) {
            val batch = List(random.nextInt(1, 5)) {
                val targets = listOf("en", "ja", "ko", "fr").take(random.nextInt(1, 5))
                TranslatedSentence(TranslationLine("zh", text()), targets.map { TranslationLine(it, text()) })
            }
            val show = random.nextBoolean()
            val pages = PagePlanner.plan(batch, show, random.nextBoolean())
            assertRoundTrip(pages, batch, show)
        }
    }

    /** Expected inputs here have already had any protocol and duplicate languages removed. */
    private fun assertRoundTrip(pages: List<TranslationPage>, expected: List<TranslatedSentence>, show: Boolean) {
        val lines = mutableMapOf<Triple<Int, String, Boolean>, String>()
        for ((index, sentence) in expected.withIndex()) {
            if (show) lines[Triple(index, sentence.source.language, true)] = sentence.source.text
            for (line in sentence.translations) lines[Triple(index, line.language, false)] = line.text
        }
        val actual = mutableMapOf<Triple<Int, String, Boolean>, StringBuilder>()
        for ((index, page) in pages.withIndex()) {
            assertTrue(page.text.length <= CHAT_LIMIT)
            assertTrue(chatLines(page.text) <= LINE_LIMIT)
            assertEquals("", textProblem(page.text))
            val prefix = if (pages.size == 1) "" else "${index + 1}/${pages.size} "
            assertTrue(page.text.startsWith(prefix))
            var cursor = prefix.length
            assertTrue(page.spans.isNotEmpty())
            for (span in page.spans) {
                val key = Triple(span.sentenceIndex, span.language, span.original)
                val rebuilt = actual.getOrPut(key) { StringBuilder() }
                assertEquals(rebuilt.length, span.lineStart)
                assertTrue(span.pageStart >= cursor && span.pageEnd > span.pageStart)
                val tag = span.language.uppercase() + " "
                assertTrue(page.text.substring(cursor, span.pageStart) in listOf("", " ", "\n", tag, "\n$tag"))
                val content = page.text.substring(span.pageStart, span.pageEnd)
                assertEquals(lines.getValue(key).substring(span.lineStart, span.lineEnd), content)
                rebuilt.append(content)
                cursor = span.pageEnd
            }
            assertEquals(page.text.length, cursor)
        }
        assertEquals(lines, actual.mapValues { it.value.toString() })
    }
}
