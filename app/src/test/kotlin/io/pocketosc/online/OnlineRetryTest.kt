package io.pocketosc.online

import kotlin.math.abs
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class OnlineRetryTest {
    @Test fun onlyConnectionTimeoutAndServerErrorsAreEligible() = runBlocking {
        for (reason in OnlineError.entries) {
            val failure = OnlineException(reason)
            if (reason in setOf(OnlineError.NETWORK, OnlineError.TIMEOUT, OnlineError.SERVER)) {
                assertTrue(failure.temporary)
                continue
            }
            var requests = 0
            var alerts = 0
            val retry = OnlineRetry { alerts++ }
            val error = runCatching { retry.run<Unit> { requests++; throw failure } }.exceptionOrNull()
            assertSame(failure, error)
            assertEquals(1, requests)
            assertEquals(if (reason == OnlineError.NO_SPEECH) 0 else 1, alerts)
        }
    }

    @Test fun repeatedOutagesRingAgainOnlyAfterRecovery() = runBlocking {
        var alerts = 0
        var calls = 0
        val retry = OnlineRetry { alerts++ }
        suspend fun failed() {
            val error = runCatching {
                retry.run<Unit>(remainingMs = { 1_000L }) { calls++; failOnline(OnlineError.NETWORK) }
            }.exceptionOrNull()
            assertEquals(OnlineError.NETWORK, (error as OnlineException).reason)
            assertTrue(retry.failing)
        }
        failed()
        failed()
        assertEquals(1, alerts)
        assertEquals(2, calls)
        assertEquals("ok", retry.run { "ok" })
        assertFalse(retry.failing)
        failed()
        assertEquals(2, alerts)
    }

    @Test fun aStalledRequestIsCancelledAndItsTimeoutIsReportedOnce() = runBlocking {
        var cancelled = false
        var alerts = 0
        val retry = OnlineRetry { alerts++ }
        val error = runCatching {
            retry.run<Unit>(budgetMs = 80L) {
                try { awaitCancellation() } finally { cancelled = true }
            }
        }.exceptionOrNull()
        assertTrue(cancelled)
        assertEquals(OnlineError.TIMEOUT, (error as OnlineException).reason)
        assertEquals(1, alerts)
    }

    @Test fun parentCancellationIsSilentEvenIfTheAdapterReportsAnErrorOnExit() = runBlocking {
        val retry = OnlineRetry { error("Unexpected alert") }
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            retry.run<Unit> {
                try { awaitCancellation() } finally { failOnline(OnlineError.NETWORK) }
            }
        }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertFalse(retry.failing)
    }

    @Test fun dingIsOneShortSoftPulseWithoutEdgeClicks() {
        val pcm = OnlineChime.ding()
        assertEquals(3_840, pcm.size)
        assertEquals(0, pcm.first().toInt())
        assertEquals(0, pcm.last().toInt())
        fun peak(start: Int, end: Int) = (start until end).maxOf { abs(pcm[it].toInt()) }
        assertTrue(peak(0, pcm.size) in 4_000..6_400)
        assertTrue(peak(pcm.size / 2, pcm.size) < 900)
        assertTrue(peak(pcm.size - 240, pcm.size) < 180)
    }
}
