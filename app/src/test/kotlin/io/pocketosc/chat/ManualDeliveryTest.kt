package io.pocketosc.chat

import io.pocketosc.translation.Translator
import java.net.InetSocketAddress
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ManualDeliveryTest {
    private val source = ManualDraft(1, InetSocketAddress("127.0.0.1", 9000), "等我。", true, false, "en", false)

    @Test fun postTakesOverRunningInferenceWithoutCancellingIt() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val done = CompletableDeferred<String>()
        val sends = mutableListOf<Pair<String, Boolean>>()
        var calls = 0
        val manual = ManualDelivery(this, { draft ->
            planManual(draft, Translator { _, _ -> calls++; started.complete(Unit); done.await() })
        }, { _, text, sound -> sends += text to sound }, { _, _ -> }, pause = {})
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
        }, { draft, _, sound -> assertFalse(sound); sends.add(draft.revision); sent.complete(Unit) },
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
            { _, _, sound -> sends += ms to sound; ms += 100L }, { _, _ -> }, { ms }, { ms += it })
        manual.post(source) { _, _ -> }
        assertEquals(listOf(0L to true, 3100L to false, 9200L to false), sends)
        val paused = CompletableDeferred<Unit>()
        val pending = ManualDelivery(this, { PlannedMessage("test", listOf("a", "b")) },
            { _, _, sound -> sends += ms to sound }, { _, _ -> }, pause = { paused.complete(Unit); awaitCancellation() })
        val job = launch { pending.post(source) { _, _ -> } }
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
}
