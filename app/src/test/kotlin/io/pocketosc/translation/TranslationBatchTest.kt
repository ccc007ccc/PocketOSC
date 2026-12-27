package io.pocketosc.translation

import io.pocketosc.chat.Chatbox
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TranslationBatchTest {
    private val pair = PreviewSample.PAIR.segments()
    private val recognizer = Recognizer { TranslationLine("zh", if (it === pair.first()) "前。" else "后。") }

    @Test fun samplesUseOnlyOpenFramesAndProduceValidOrderedPages() = runBlocking {
        assertEquals(listOf(AudioSegment.End.SILENCE, AudioSegment.End.MUTED), pair.map { it.reason })
        assertTrue(pair.all { it.pcm.none { sample -> sample < 0 } })
        for ((targets, sizes) in listOf(listOf("en") to listOf(35, 43), listOf("en", "ja") to listOf(44, 52))) {
            for ((idx, size) in sizes.withIndex()) {
                val pages = PreviewSample.SHORT.pages(TranslationOptions(targets, idx == 1))
                assertEquals(size, pages.single().text.length)
            }
        }
        val long = PreviewSample.LONG.pages(TranslationOptions(listOf("ko", "en", "ja"), true, true))
        assertTrue(long.size > 1)
        for (page in long) {
            assertTrue(pageDurationMs(page.text) in 3_000L..7_000L)
            Chatbox.packet(page.text, publish = false)
        }
        assertEquals("Wait for me in front of the mirror. I'll go get Lin.",
            PreviewSample.PAIR.pages(TranslationOptions()).single().text)
    }

    @Test fun outOfOrderCompletionCannotReorderTurnsOrReplaceFailedLanguage() = runBlocking {
        val completed = mutableListOf<String>()
        val later = CompletableDeferred<Unit>()
        val batch = TranslationBatch(recognizer, Translator { line, target ->
            if (target == "ja") error("unavailable")
            if (line.text == "前。") later.await() else later.complete(Unit)
            completed.add(line.text)
            target + line.text
        })
        val results = batch.preview(pair, TranslationOptions(listOf("zh", "en", "ja")))
        assertEquals(listOf("后。", "前。"), completed)
        assertEquals(listOf("en前。", "en后。"), results.map { it.sentence.translations.single().text })
        assertTrue(results.all { it.missing == listOf("ja") })
    }

    @Test fun timeoutAndCancellationNeverInventTranslations() = runBlocking {
        val batch = TranslationBatch(recognizer, Translator { _, lang ->
            if (lang == "ja") awaitCancellation() else "ok"
        }, timeoutMs = 200)
        val result = batch.preview(pair.take(1), TranslationOptions(listOf("ja", "en"))).single()
        assertEquals(listOf("ja"), result.missing)
        assertEquals("ok", result.sentence.translations.single().text)
        val started = CompletableDeferred<Unit>()
        var delivered = false
        val work = launch {
            TranslationBatch(recognizer, Translator { _, _ -> started.complete(Unit); awaitCancellation() })
                .preview(pair, TranslationOptions())
            delivered = true
        }
        started.await()
        work.cancelAndJoin()
        assertFalse(delivered)
    }
}
