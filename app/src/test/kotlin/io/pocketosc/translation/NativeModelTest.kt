package io.pocketosc.translation

import io.pocketosc.components.ComponentFiles
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NativeModelTest {
    private class Fixture {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            uncaught += e
        })
        val events = CopyOnWriteArrayList<String>()
        var open: () -> Long = { 1L }
        var close: () -> Unit = {}
        val released = CompletableDeferred<Unit>()

        fun model(idleMs: Long = 60_000) = NativeModel(owner, acquire = {
            events += "acquire"
            ComponentFiles(emptyMap()) {
                events += "release"
                released.complete(Unit)
            }
        }, open = {
            events += "open"
            open()
        }, close = { events += "close $it"; close() }, idleMs = idleMs)
    }

    private fun exercise(body: suspend CoroutineScope.(Fixture) -> Unit) = runBlocking {
        val fixture = Fixture()
        try {
            withTimeout(5_000) { body(fixture) }
        } finally {
            fixture.owner.coroutineContext.job.cancelAndJoin()
        }
        assertTrue(fixture.uncaught.toString(), fixture.uncaught.isEmpty())
    }

    @Test fun warmAndRegularInferenceShareOneLeaseUntilExplicitUnload() = exercise { f ->
        val model = f.model()
        assertEquals(WarmState.COLD, model.warmState.value)
        model.warm {
            assertEquals(1L, it)
            assertEquals(WarmState.WARMING, model.warmState.value)
        }
        model.warm { fail("Redundant preparation") }
        assertEquals("ok", model.run { "ok" })
        assertEquals(WarmState.READY, model.warmState.value)
        model.unloadAndWait()
        model.unloadAndWait()
        assertEquals(WarmState.COLD, model.warmState.value)
        assertEquals(listOf("acquire", "open", "close 1", "release"), f.events)
    }

    @Test fun userRequestReusesModelWhenBackgroundPreparationIsCancelledDuringOpen() = exercise { f ->
        val opening = CompletableDeferred<Unit>()
        val complete = CountDownLatch(1)
        f.open = {
            opening.complete(Unit)
            check(complete.await(3, TimeUnit.SECONDS))
            7L
        }
        val model = f.model()
        val warm = launch { model.warm { fail("Cancelled warmup must not infer") } }
        opening.await()
        assertEquals(WarmState.LOADING, model.warmState.value)
        warm.cancel()
        val actual = async { model.run { it } }
        complete.countDown()
        warm.join()
        assertEquals(7L, actual.await())
        assertEquals(listOf("acquire", "open"), f.events)
        assertEquals(WarmState.READY, model.warmState.value)
    }

    @Test fun cancelledPreviewDoesNotEvictReadyModelOrReturnStaleOutput() = exercise { f ->
        val model = f.model()
        model.warm { }
        val started = CompletableDeferred<Unit>()
        val preview = launch {
            model.run {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        preview.cancelAndJoin()
        assertEquals(WarmState.READY, model.warmState.value)
        assertEquals("final", model.run { "final" })
        assertEquals(listOf("acquire", "open"), f.events)
    }

    /** Simulate cancellation while a synchronous JNI graph call is still in flight. */
    private suspend fun cancelQnn(model: NativeModel<Long>, output: ByteArray?) = coroutineScope {
        val request = launch {
            model.run {
                val job = currentCoroutineContext().job
                runQnnRequest(job) { cancelled ->
                    assertFalse(cancelled.getAsBoolean())
                    job.cancel()
                    assertTrue(cancelled.getAsBoolean())
                    output
                }
            }
        }
        request.join()
        assertTrue(request.isCancelled)
    }

    @Test fun cooperativeQnnCancellationKeepsTheReadyLease() = exercise { f ->
        val model = f.model()
        model.warm { }
        cancelQnn(model, byteArrayOf())
        assertEquals(WarmState.READY, model.warmState.value)
        assertEquals(1L, model.run { it })
        assertEquals(listOf("acquire", "open"), f.events)
    }

    @Test fun qnnGraphFailureDuringCancellationStillRetiresTheHandle() = exercise { f ->
        val model = f.model()
        model.warm { }
        cancelQnn(model, null)
        assertEquals(WarmState.FAILED, model.warmState.value)
        assertEquals(listOf("acquire", "open", "close 1", "release"), f.events)
        f.open = { 2L }
        assertEquals(2L, model.run { it })
    }

    @Test fun failureDropsEvenAWarmContextAndNextRequestReopensIt() = exercise { f ->
        val model = f.model()
        model.warm { }
        val failed = runCatching { model.run<Unit> { error("native decode failed") } }
        assertTrue(failed.isFailure)
        assertEquals(WarmState.FAILED, model.warmState.value)
        assertEquals(listOf("acquire", "open", "close 1", "release"), f.events)
        f.open = { 2L }
        assertEquals(2L, model.run { it })
        assertEquals(WarmState.READY, model.warmState.value)
    }

    @Test fun failedLoadReleasesTheLeaseAndConvertsNativeLinkageErrors() = exercise { f ->
        val model = f.model()
        for (open in listOf<() -> Long>({ 0L }, { throw UnsatisfiedLinkError() })) {
            f.open = open
            val failure = runCatching { model.warm { fail("Model did not initialize") } }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertEquals(WarmState.FAILED, model.warmState.value)
        }
        assertEquals(List(2) { listOf("acquire", "open", "release") }.flatten(), f.events)
    }

    @Test fun failedCloseKeepsOriginalErrorAndReleasesLeaseForRetry() = exercise { f ->
        val model = f.model()
        val failure = IllegalStateException("inference failed")
        val cleanup = UnsatisfiedLinkError("close failed")
        f.close = { throw cleanup }
        val error = runCatching { model.run<Unit> { throw failure } }.exceptionOrNull()
        assertEquals(failure.message, error?.message)
        assertSame(cleanup, failure.suppressed.single())
        assertEquals(WarmState.FAILED, model.warmState.value)
        assertEquals(listOf("acquire", "open", "close 1", "release"), f.events)
        f.close = {}
        f.open = { 2L }
        assertEquals(2L, model.run { it })
        model.unloadAndWait()
        assertEquals(WarmState.COLD, model.warmState.value)
    }

    @Test fun idleAndOwnerCleanupFailuresCannotEscapeBackgroundJobs() = exercise { f ->
        val model = f.model(idleMs = 20)
        f.close = { error("driver refused close") }
        model.warm { }
        model.warmState.first { it == WarmState.FAILED }
        assertEquals(listOf("acquire", "open", "close 1", "release"), f.events)
        model.retain(true)
        model.warm { }
        f.owner.coroutineContext.job.cancelAndJoin()
        assertEquals(WarmState.FAILED, model.warmState.value)
        assertEquals(List(2) { listOf("acquire", "open", "close 1", "release") }.flatten(), f.events)
    }

    @Test fun cleanupDoesNotHideFatalErrors() {
        assertThrows(AssertionError::class.java) {
            closeNative(null) { throw AssertionError("fatal") }
        }
    }

    @Test fun ownerShutdownWaitsForAnExternalRequestBeforeClosing() = exercise { f ->
        val model = f.model()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val request = async {
            model.run {
                started.complete(Unit)
                finish.await()
                f.events += "inference complete"
            }
        }
        started.await()
        f.owner.cancel()
        assertEquals(listOf("acquire", "open"), f.events)
        finish.complete(Unit)
        request.join()
        f.owner.coroutineContext.job.join()
        assertTrue(request.isCancelled)
        assertEquals(listOf("acquire", "open", "inference complete", "close 1", "release"), f.events)
        assertTrue(runCatching { model.run { true } }.exceptionOrNull() is CancellationException)
        assertEquals(WarmState.COLD, model.warmState.value)
    }

    @Test fun retainedReadyModelSurvivesIdleThenExpiresOnRelease() = exercise { f ->
        val model = f.model(idleMs = 40)
        model.retain(true)
        model.warm { }
        assertNull(withTimeoutOrNull(120) { f.released.await() })
        model.retain(false)
        f.released.await()
        model.unloadAndWait()
        assertEquals(WarmState.COLD, model.warmState.value)
        assertEquals(listOf("acquire", "open", "close 1", "release"), f.events)
    }

    @Test fun objectHandlesCloseBeforeTheirLeaseOnFailureAndOnExplicitUnload() = exercise { f ->
        val model = NativeModel(f.owner, acquire = {
            f.events += "acquire"
            ComponentFiles(emptyMap()) { f.events += "release" }
        }, open = { Any().also { f.events += "open" } }, close = { f.events += "close" })
        val first = model.run { it }
        assertSame(first, model.run { it })
        val error = runCatching { model.run<Unit> { error("graph failed") } }.exceptionOrNull()
        assertEquals("graph failed", error?.message)
        assertEquals(WarmState.FAILED, model.warmState.value)
        assertNotSame(first, model.run { it })
        model.unloadAndWait()
        model.unloadAndWait()
        assertEquals(List(2) { listOf("acquire", "open", "close", "release") }.flatten(), f.events)
    }
}
