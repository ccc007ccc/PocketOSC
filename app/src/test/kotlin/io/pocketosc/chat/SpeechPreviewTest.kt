package io.pocketosc.chat

import io.pocketosc.online.OnlineError
import io.pocketosc.online.OnlineException
import io.pocketosc.online.notice
import io.pocketosc.translation.Translator
import java.net.InetSocketAddress
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SpeechPreviewTest {
    private val draft = ManualDraft(12, InetSocketAddress("127.0.0.1", 9000), "你好。", true, false, "en", false)

    private class Publication(
        scope: CoroutineScope,
        translator: Translator,
        update: (String, String) -> Unit = { _, _ -> },
        private val send: (String) -> Unit = { error("Unexpected provisional packet") },
    ) : LiveSpeech(scope, translator, true, { true }, { true }, update) {
        override suspend fun publish(draft: ManualDraft, page: String) { send(page) }
        override suspend fun needsFinal(message: PlannedMessage, sound: Boolean) = true
    }

    @Test fun liveFailureSurvivesCloseAndRejectsLaterWordsAndAutomaticPosting() = runBlocking {
        var calls = 0
        val statuses = mutableListOf<String>()
        val failed = CompletableDeferred<Unit>()
        val expected = OnlineException(OnlineError.RATE_LIMIT, 429)
        val live = Publication(this, Translator { _, _ -> calls++; throw expected }, update = { text, status ->
            assertTrue(text.isEmpty())
            statuses += status
            if (status == expected.notice()) failed.complete(Unit)
        })
        try {
            live.offer(draft)
            withTimeout(2_000) { failed.await() }
            live.offer(draft.copy(text = "还有一句。"))
            live.release()
            live.close()
            assertFalse(live.claim())
            assertEquals(expected.notice(), live.failure)
            assertEquals(expected.notice(), statuses.last())
            assertEquals(1, calls)
        } finally { live.close() }
    }

    @Test fun releasingDuringPaidTranslationHandsOffExactlyOneRequestAndOneFinalPacket() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<String>()
        var calls = 0
        val packets = mutableListOf<String>()
        val live = Publication(this, Translator { _, _ -> calls++; started.complete(Unit); release.await() })
        val delivery = ManualDelivery(this, { error("Repeated translation") },
            { _, text, _, _ -> packets += text }, { _, _ -> })
        try {
            live.offer(draft)
            withTimeout(2_000) { started.await() }
            live.offer(draft.copy(text = "过时的预览。"))
            live.release()
            assertTrue(live.claim())
            assertFalse(live.claim())
            val post = async(start = CoroutineStart.UNDISPATCHED) {
                delivery.post(draft, speech = live) { _, _ -> }
            }
            live.close() // The UI drops the completed press immediately after handing it off.
            release.complete("Hello.")
            assertEquals("Hello.", withTimeout(2_000) { post.await() }.text)
            assertEquals(listOf("Hello."), packets)
            assertEquals(1, calls)
        } finally { release.cancel(); live.close() }
    }

    @Test fun failureAfterReleaseDoesNotResubmitEvenIfTheFinalRecognitionChanged() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val expected = OnlineException(OnlineError.AUTH, 401)
        val live = Publication(this, Translator { _, _ -> started.complete(Unit); resume.await(); throw expected })
        val delivery = ManualDelivery(this, { error("Repeated translation") },
            { _, _, _, _ -> error("Original text leaked") }, { _, _ -> })
        try {
            live.offer(draft)
            withTimeout(2_000) { started.await() }
            live.release()
            assertTrue(live.claim())
            resume.complete(Unit)
            val failure = runCatching {
                delivery.post(draft.copy(text = "你好。请等我。"), speech = live) { _, _ -> }
            }.exceptionOrNull()
            assertEquals(expected.notice(), (failure as ManualProblem).reason)
        } finally { resume.cancel(); live.close() }
    }

    @Test fun cancellingAnUnclaimedPressCancelsTheOutstandingCloudTranslation() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val live = Publication(this, Translator { _, _ ->
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        })
        try {
            live.offer(draft)
            withTimeout(2_000) { started.await() }
            live.release()
            live.close()
            withTimeout(2_000) { cancelled.await() }
            assertNull(live.failure)
        } finally { live.close() }
    }

    @Test fun aCompleteIdenticalTranslationCanBeClaimedOnlyOnceByTheSamePress() = runBlocking {
        var calls = 0
        val preview = SpeechPreview(Translator { _, _ -> calls++; "Hello." })
        preview.render(draft)
        assertEquals("Hello.", preview.take(draft)?.text)
        assertNull(preview.take(draft))
        assertEquals(1, calls)
        for (changed in listOf(draft.copy(text = "别的"), draft.copy(revision = 15), draft.copy(sound = false),
            draft.copy(address = InetSocketAddress("127.0.0.1", 9999)), draft.copy(language = "ja"),
            draft.copy(original = true), draft.copy(split = true))) {
            preview.render(draft)
            assertNull(preview.take(changed))
            assertNull(preview.take(draft))
        }
    }

    @Test fun speechKeepsRollingWithSplitOffWithoutClippingTheConfirmedDraft() = runBlocking {
        val spoken = draft.copy(text = "旧".repeat(150) + "。跟上我！", language = null)
        val preview = SpeechPreview(null)
        assertEquals("跟上我！" to true, preview.render(spoken))
        assertNull(preview.take(spoken))
        assertTrue(runCatching { planManual(spoken, null) }.exceptionOrNull() is ManualProblem)
        val expanded = SpeechPreview(Translator { _, _ -> "translated ".repeat(28) + "now" })
        val (page, rolled) = expanded.render(draft)
        assertTrue(rolled && page.endsWith("now") && page.length <= CHAT_LIMIT)
        assertThrows(ManualProblem::class.java) { expanded.take(draft) }
        assertNull(expanded.take(draft))
    }
}
