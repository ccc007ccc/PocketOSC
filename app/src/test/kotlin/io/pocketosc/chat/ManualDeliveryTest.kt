package io.pocketosc.chat

import io.pocketosc.online.OnlineError
import io.pocketosc.online.OnlineException
import io.pocketosc.online.notice
import io.pocketosc.translation.Translator
import java.net.InetSocketAddress
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ManualDeliveryTest {
    private val source = ManualDraft(1, InetSocketAddress("127.0.0.1", 9000), "等我。", true, false, "en", false)

    @Test fun failedExtensionStopsLiveTypingWithoutSendingAnOriginal() = runBlocking {
        val owner = CoroutineScope(coroutineContext + SupervisorJob())
        val states = mutableListOf<String>()
        var stops = 0
        val manual = ManualDelivery(owner, { throw io.pocketosc.extensions.ExtensionUnavailableException() },
            { _, _, _, _ -> fail("No text should be sent") }, { _, message -> states += message },
            pause = {}, path = { TranslationPath.EXTENSION }, stopLive = { stops++ })
        try {
            manual.update(source)
            withTimeout(1_000) { while (stops == 0) delay(1) }
            assertEquals(listOf("", io.pocketosc.translation.EXTENSION_TRANSLATING,
                io.pocketosc.translation.EXTENSION_FAILED), states)
            assertEquals(1, stops)
        } finally { owner.cancel() }
    }

    @Test fun liveTypingSurvivesTemporaryErrorsAndOnlyPublishesTheNextEdit() = runBlocking {
        val owner = CoroutineScope(coroutineContext + SupervisorJob())
        val sent = mutableListOf<String>()
        var stops = 0
        val failure = OnlineException(OnlineError.TIMEOUT)
        val warned = CompletableDeferred<Unit>()
        val manual = ManualDelivery(owner, { draft ->
            if (draft.revision == 1L) throw failure
            PlannedMessage("Next.", listOf("Next."))
        }, { _, text, _, _ -> sent += text }, { _, notice ->
            if (notice == failure.notice()) warned.complete(Unit)
        }, pause = {}, path = { TranslationPath.CLOUD }, stopLive = { stops++ })
        try {
            manual.update(source)
            withTimeout(1_000) { warned.await() }
            assertTrue(sent.isEmpty())
            manual.update(source.copy(revision = 2, text = "下一句。"))
            withTimeout(1_000) { while (sent.isEmpty()) delay(1) }
            assertEquals(listOf("Next."), sent)
            assertEquals(0, stops)
        } finally { owner.cancel() }
    }

    @Test fun postTakesOverRunningInferenceWithoutCancellingIt() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val done = CompletableDeferred<String>()
        val sends = mutableListOf<Pair<String, Boolean>>()
        var calls = 0
        val manual = ManualDelivery(this, { draft ->
            planManual(draft, Translator { _, _ -> calls++; started.complete(Unit); done.await() })
        }, { _, text, sound, _ -> sends += text to sound }, { _, _ -> }, pause = {})
        manual.update(source)
        started.await()
        val final = async(start = CoroutineStart.UNDISPATCHED) { manual.post(source) { _, _ -> } }
        manual.cancelLive()
        done.complete("Wait for me.")
        assertEquals("Wait for me.", final.await().text)
        assertEquals(1, calls)
        assertEquals(listOf("Wait for me." to true), sends)
    }

    @Test fun oldResultCannotReplaceNewerEditAndLiveNeverPlaysSound() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        val sent = CompletableDeferred<Unit>()
        val sends = mutableListOf<Long>()
        val manual = ManualDelivery(this, { draft ->
            if (draft.revision == 1L) { ready.complete(Unit); awaitCancellation() }
            PlannedMessage("go", listOf("go"))
        }, { draft, _, sound, _ -> assertFalse(sound); sends.add(draft.revision); sent.complete(Unit) },
            { _, _ -> }, pause = {})
        manual.update(source)
        ready.await()
        manual.update(source.copy(revision = 2))
        sent.await()
        assertEquals(listOf(2L), sends)
    }

    @Test fun pagesPacedAfterActualSendAndCancelledBeforeNextPage() = runBlocking {
        var ms = 0L
        val sends = mutableListOf<Pair<Long, Boolean>>()
        val manual = ManualDelivery(this, { PlannedMessage("test", listOf("a", "b".repeat(120), "c")) },
            { _, _, sound, _ -> sends += ms to sound; ms += 100L }, { _, _ -> }, { ms }, { ms += it })
        manual.post(source.copy(split = true)) { _, _ -> }
        assertEquals(listOf(0L to true, 5100L to false, 10200L to false), sends)
        val paused = CompletableDeferred<Unit>()
        val pending = ManualDelivery(this, { PlannedMessage("test", listOf("a", "b")) },
            { _, _, sound, _ -> sends += ms to sound }, { _, _ -> }, pause = { paused.complete(Unit); awaitCancellation() })
        val job = launch { pending.post(source.copy(split = true)) { _, _ -> } }
        paused.await()
        job.cancelAndJoin()
        assertEquals(4, sends.size)
    }

    @Test fun splitIsCheckedAfterTranslationAndFailureCannotPublishOriginal() = runBlocking {
        val long = "go ".repeat(68).trim()
        val fake = Translator { _, _ -> long }
        val result = planManual(source.copy(split = true), fake)
        assertEquals(long, result.text)
        assertEquals(2, result.pages.size)
        assertTrue(result.pages.all { textProblem(it).isEmpty() })
        assertTrue(runCatching { planManual(source, fake) }.exceptionOrNull() is ManualProblem)
        assertTrue(runCatching { planManual(source, null) }.isFailure)
        assertTrue(runCatching { planManual(source, Translator { _, _ -> "  " }) }.isFailure)
        val original = planManual(source.copy(original = true), Translator { _, _ -> "Wait." })
        assertEquals("等我。\nWait.", original.pages.single())
        assertEquals("等我。", planManual(source.copy(language = null), null).pages.single())
    }

    @Test fun multiPagePostTranslatesOnceAndPacesEveryPageAndRoundFromTheActualSend() = runBlocking {
        val frozen = source.copy(split = true, splitSeconds = 3, splitCycles = 2)
        val translated = "go ".repeat(68).trim()
        val sent = mutableListOf<Pair<String, Boolean>>()
        val times = mutableListOf<Long>()
        val waits = mutableListOf<Long>()
        val progress = mutableListOf<Pair<Int, Int>>()
        var translations = 0
        var interrupts = 0
        var time = 0L
        val delivery = ManualDelivery(this, { draft ->
            planManual(draft, Translator { _, _ -> translations++; translated })
        }, { draft, page, sound, reading ->
            assertEquals(3_000L, reading)
            assertEquals(frozen, draft)
            assertFalse(page.contains(source.text))
            sent += page to sound
            times += time
            time += 80
        }, { _, _ -> }, now = { time }, pause = { waits += it; time += it })
        val result = delivery.post(frozen, onFirstPageSent = {
            assertEquals(1, sent.size)
            interrupts++
        }) { index, count -> progress += index to count }
        assertEquals(translated, result.text)
        assertEquals(1, translations)
        assertEquals(1, interrupts)
        assertEquals(listOf(0 to 2, 1 to 2, 0 to 2, 1 to 2), progress)
        assertEquals(sent.take(2), sent.takeLast(2))
        assertEquals(listOf(true, false, true, false), sent.map { it.second })
        assertEquals(listOf(3_000L, 3_000L, 3_000L), waits)
        assertEquals(listOf(0L, 3_080L, 6_160L, 9_240L), times)
    }

    @Test fun singlePagePostsNeverLoopOrEnterTheInterruptibleState() = runBlocking {
        val sent = mutableListOf<Boolean>()
        val delivery = ManualDelivery(this, {
            planManual(it, Translator { _, _ -> "a".repeat(130) })
        }, { _, _, sound, _ -> sent += sound }, { _, _ -> }, pause = { error("Unexpected delay") })
        delivery.post(source.copy(split = true, splitCycles = 5), onFirstPageSent = {
            error("Single message cannot be interrupted")
        }) { _, count -> assertEquals(1, count) }
        assertEquals(listOf(true), sent)
    }

    @Test fun onlyApprovedDurationsAndFiniteCycleCountsCanBeFrozen() {
        for (step in listOf(3, 5, 7, 10, 15)) for (rounds in 1..5) {
            source.copy(split = true, splitSeconds = step, splitCycles = rounds)
        }
        for (seconds in listOf(-1, 0, 2, 4, 16, 60)) {
            assertThrows(IllegalArgumentException::class.java) { source.copy(splitSeconds = seconds) }
        }
        for (rounds in listOf(-1, 0, 6, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { source.copy(splitCycles = rounds) }
        }
    }

    @Test fun cancellingBetweenRoundsPermanentlyDiscardsAllRemainingPages() = runBlocking {
        val sent = mutableListOf<String>()
        val wait = CompletableDeferred<Unit>()
        val delivery = ManualDelivery(this, {
            PlannedMessage("first", listOf("one", "two"))
        }, { _, page, _, _ -> sent += page }, { _, _ -> }, pause = {
            if (sent.size == 2) { wait.complete(Unit); awaitCancellation() }
        })
        val old = launch { delivery.post(source.copy(split = true, splitCycles = 4)) { _, _ -> } }
        wait.await()
        old.cancelAndJoin()
        assertEquals(listOf("one", "two"), sent)
    }

    @Test fun aFailedPageEndsAllRoundsWithoutRetryOrOriginalFallback() = runBlocking {
        val sent = mutableListOf<String>()
        val draft = source.copy(split = true, splitCycles = 3)
        val failed = ManualDelivery(this, { PlannedMessage("ok", listOf("1", "2", "3")) },
            { _, page, _, _ ->
                sent += page
                if (page == "2") throw java.io.IOException()
            }, { _, _ -> }, pause = {})
        val problem = runCatching { failed.post(draft) { _, _ -> } }.exceptionOrNull()
        assertTrue(problem is java.io.IOException)
        assertEquals(listOf("1", "2"), sent)
    }
}
