package io.pocketosc.translation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class VoiceCaptionDeliveryTest {
    @Test fun newestCaptionWinsWhileWaitingForTheChatbox() = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val window = CompletableDeferred<Unit>()
        val sent = CompletableDeferred<String>()
        val delivery = VoiceCaptionDelivery(scope, { _, text, _ -> sent.complete(text); true }, {},
            { error("Unexpected send failure") }, awaitWire = { window.await() })
        try {
            delivery.offer(1, 0, listOf("Original"))
            delivery.offer(1, 0, listOf("Partial"))
            delivery.offer(1, 0, listOf("Refined"))
            window.complete(Unit)
            assertEquals("Refined", withTimeout(1000) { sent.await() })
        } finally { delivery.stop(); scope.cancel() }
    }

    @Test fun cancelStaleCaptionsBeforeTheReadingWindowCloses() = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val window = CompletableDeferred<Unit>()
        val sent = mutableListOf<Pair<Long, String>>()
        var time = 0L
        val delivery = VoiceCaptionDelivery(scope, { generation, text, _ -> sent += generation to text; true }, {},
            { error("Unexpected send failure") }, awaitWire = { window.await() }, now = { time }, interval = { 0 })
        try {
            delivery.offer(1, 0, listOf("Before the recording is reset"))
            delivery.invalidate(1)
            delivery.offer(2, 0, listOf("Before a manual message"))
            delivery.yieldToManual()
            delivery.offer(2, 0, listOf("Too old to send"))
            time = 12_000
            window.complete(Unit)
            delay(10)
            assertTrue(sent.isEmpty())
            delivery.offer(3, 0, listOf("New speech"))
            withTimeout(1000) { while (sent.isEmpty()) delay(1) }
            assertEquals(listOf(3L to "New speech"), sent)
        } finally { delivery.stop(); scope.cancel() }
    }

    @Test fun deduplicatesIdenticalUpdatesAndPacesContinuations() = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        val delivery = VoiceCaptionDelivery(scope, { _, text, _ ->
            sent += text
            if (sent.size == 1) first.complete(Unit) else second.complete(Unit)
            true
        }, {}, { error("Unexpected send failure") }, interval = { 60 })
        try {
            val pages = listOf("1/2 First", "2/2 Second")
            delivery.offer(1, 0, pages)
            withTimeout(1000) { first.await() }
            assertEquals(pages.take(1), sent)
            delivery.offer(1, 0, pages)
            withTimeout(1000) { second.await() }
            assertEquals(pages, sent)
            delivery.offer(1, 0, listOf(pages.last()))
            delay(90)
            assertEquals(pages, sent)
        } finally { delivery.stop(); scope.cancel() }
    }

    @Test fun stopCancelsInFlightDeliveryBeforePacketEmission() = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val entered = CompletableDeferred<Unit>()
        val mayEmit = CompletableDeferred<Unit>()
        var sent = false
        val delivery = VoiceCaptionDelivery(scope, { _, _, _ ->
            entered.complete(Unit)
            mayEmit.await()
            sent = true
            true
        }, {}, { error("Unexpected send failure") })
        try {
            delivery.offer(1, 0, listOf("Discard this caption"))
            withTimeout(1000) { entered.await() }
            delivery.stop()
            delivery.offer(2, 0, listOf("Never reopen"))
            mayEmit.complete(Unit)
            delay(10)
            assertFalse(sent)
        } finally { delivery.stop(); scope.cancel() }
    }

    @Test fun aNewCaptionSupersedesOneStillPreparingItsPacket() = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val entered = CompletableDeferred<Unit>()
        val mayEmit = CompletableDeferred<Unit>()
        val sent = CompletableDeferred<String>()
        val delivery = VoiceCaptionDelivery(scope, { _, text, isLatest ->
            entered.complete(Unit)
            mayEmit.await()
            if (isLatest()) { sent.complete(text); true } else false
        }, {}, { error("Unexpected send failure") })
        try {
            delivery.offer(1, 0, listOf("First draft"))
            withTimeout(1000) { entered.await() }
            delivery.offer(1, 0, listOf("Refined result"))
            mayEmit.complete(Unit)
            assertEquals("Refined result", withTimeout(1000) { sent.await() })
        } finally { delivery.stop(); scope.cancel() }
    }

    @Test fun identicalTextFromANewSpeechBlockIsSentAgain() = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val sent = mutableListOf<String>()
        val delivery = VoiceCaptionDelivery(scope, { _, text, _ -> sent += text; true }, {},
            { error("Unexpected send failure") }, interval = { 0 })
        try {
            delivery.offer(1, 0, listOf("Yes."))
            withTimeout(1000) { while (sent.size < 1) delay(1) }
            delivery.offer(1, 0, listOf("Yes."))
            delay(10)
            assertEquals(1, sent.size)
            delivery.offer(1, 1, listOf("Yes."))
            withTimeout(1000) { while (sent.size < 2) delay(1) }
            assertEquals(listOf("Yes.", "Yes."), sent)
        } finally { delivery.stop(); scope.cancel() }
    }

    @Test fun aStartedGroupDoesNotExpireWhileItsOwnPagesAreRead() = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val sent = mutableListOf<String>()
        var time = 0L
        val pages = listOf("1/4 First", "2/4 Second", "3/4 Third", "4/4 Fourth")
        val delivery = VoiceCaptionDelivery(scope, { _, text, _ -> sent += text; true }, {},
            { error("Unexpected send failure") }, now = { time }, interval = { 1 }, awaitWire = { time += 6_500 })
        try {
            delivery.offer(1, 0, pages)
            withTimeout(1000) { while (sent.size < pages.size) delay(1) }
            assertEquals(pages, sent)
        } finally { delivery.stop(); scope.cancel() }
    }

    @Test fun aPreWireRefusalRetriesTheSamePageAndNeverSkipsIt() = runBlocking {
        for (recover in listOf(true, false)) {
            val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
            val attempts = mutableListOf<String>()
            val posted = mutableListOf<String>()
            val dropped = mutableListOf<Long>()
            val delivery = VoiceCaptionDelivery(scope, { _, text, _ ->
                attempts += text
                recover && attempts.size > 1
            }, { posted += it }, { error("Refusal is not a send failure") }, interval = { 0 }, onDropped = dropped::add)
            val pages = listOf("1/2 First", "2/2 Second")
            try {
                delivery.offer(1, 0, pages)
                withTimeout(1_500) { while (attempts.size < 2) delay(2) }
                assertEquals(listOf(pages.first()) + if (recover) pages else pages.take(1), attempts)
                assertEquals(if (recover) pages else emptyList<String>(), posted)
                assertEquals(if (recover) emptyList<Long>() else listOf(1L), dropped)
            } finally { delivery.stop(); scope.cancel() }
        }
    }

    @Test fun aSocketPreparationThatRunsPastExpiryCannotEmitAPacket() = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        var time = 0L
        val checked = CompletableDeferred<Boolean>()
        val delivery = VoiceCaptionDelivery(scope, { _, _, current ->
            time = 12_000L
            current().also { checked.complete(it) }
        }, { error("Expired caption") }, { error("Unexpected failure") }, now = { time })
        try {
            delivery.offer(1, 0, listOf("Already stale"))
            assertFalse(withTimeout(1_000) { checked.await() })
        } finally { delivery.stop(); scope.cancel() }
    }

    @Test fun staleFailureCannotStopDeliveryOfANewerCaption() = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val started = CompletableDeferred<Unit>()
        val replaced = CompletableDeferred<Unit>()
        val posted = CompletableDeferred<String>()
        val delivery = VoiceCaptionDelivery(scope, { _, text, _ ->
            if (text == "old") {
                started.complete(Unit)
                replaced.await()
                throw java.io.IOException()
            }
            true
        }, { posted.complete(it) }, { error("Superseded caption stopped the stream") })
        try {
            delivery.offer(1, 0, listOf("old"))
            withTimeout(1_000) { started.await() }
            delivery.offer(1, 1, listOf("current"))
            replaced.complete(Unit)
            assertEquals("current", withTimeout(1_000) { posted.await() })
        } finally { delivery.stop(); scope.cancel() }
    }

    @Test fun aRefinementDuringIoDoesNotResendAnAlreadyPostedFirstPage() = runBlocking {
        val scope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val written = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val packets = mutableListOf<String>()
        val displayed = mutableListOf<String>()
        val delivery = VoiceCaptionDelivery(scope, { _, text, _ ->
            packets += text
            written.complete(Unit)
            resume.await()
            true
        }, { displayed += it }, { error("Unexpected send failure") }, interval = { 0 })
        try {
            delivery.offer(1, 0, listOf("First", "Old"))
            withTimeout(1_000) { written.await() }
            delivery.offer(1, 0, listOf("First", "Revised"))
            resume.complete(Unit)
            withTimeout(1_000) { while (displayed.lastOrNull() != "Revised") delay(1) }
            assertEquals(listOf("First", "Revised"), packets)
            assertEquals(packets, displayed)
        } finally { delivery.stop(); scope.cancel() }
    }

    @Test fun budgetStartsAtCaptureAndExpiredSpeechIsDroppedOnlyOnce() = runBlocking {
        var clock = 11_500L
        val window = CompletableDeferred<Unit>()
        val dropped = mutableListOf<Long>()
        val posted = mutableListOf<String>()
        val delivery = VoiceCaptionDelivery(this, { _, text, _ -> posted += text; true }, {},
            { error("Unexpected failure") }, awaitWire = { window.await() }, now = { clock },
            capturedAt = { 0L }, onDropped = dropped::add)
        try {
            delivery.offer(7, 2, listOf("Expired while waiting"))
            clock = 12_000L
            window.complete(Unit)
            withTimeout(1_000) { while (dropped.isEmpty()) delay(1) }
            delivery.offer(8, 1, listOf("Expired before offer"))
            assertEquals(listOf(7L, 8L), dropped)
            assertTrue(posted.isEmpty())
        } finally { delivery.stop() }
    }

    @Test fun aFailedSendDropsOnlyItsCurrentGeneration() = runBlocking {
        val failed = mutableListOf<Long>()
        val sent = mutableListOf<String>()
        var failures = 0
        val delivery = VoiceCaptionDelivery(this, { generation, _, _ ->
            if (generation == 1L) throw java.io.IOException()
            true
        }, sent::add, { failures++ }, interval = { 0 }, onDropped = failed::add)
        try {
            delivery.offer(1, 0, listOf("Failed"))
            withTimeout(1_000) { while (failed.isEmpty()) delay(1) }
            delivery.offer(2, 0, listOf("Fresh"))
            withTimeout(1_000) { while (sent.isEmpty()) delay(1) }
            assertEquals(listOf(1L), failed)
            assertEquals(1, failures)
            assertEquals(listOf("Fresh"), sent)
        } finally { delivery.stop() }
    }
}
