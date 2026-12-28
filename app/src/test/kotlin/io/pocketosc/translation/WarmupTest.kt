package io.pocketosc.translation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class WarmupTest {
    private class Engine(private val name: String, private val events: MutableList<String>) : OfflineRecognizer {
        override val warmState = MutableStateFlow(WarmState.COLD)
        var retained = false
        var onUnload: () -> Unit = {}
        override fun retainWarm(value: Boolean) { retained = value }
        override suspend fun recognize(segment: AudioSegment): TranslationLine = error("No audio needed")
        override suspend fun warm() {
            if (warmState.value == WarmState.READY) return
            warmState.value = WarmState.READY
            events += "$name load"
        }
        override suspend fun unloadAndWait() {
            onUnload()
            yield() // A cancelled coroutine must still complete asynchronous teardown.
            events += "$name unload"
            warmState.value = WarmState.COLD
        }
        fun policy(scope: CoroutineScope) = Warmup(scope, ::retainWarm, ::warm)
    }

    @Test fun temporaryBenchmarkReleasesBothBeforeMeasuringAndRestoresManualWarmup() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val events = mutableListOf<String>()
        val selected = Engine("CPU", events)
        val other = Engine("QNN", events)
        val policy = selected.policy(scope)
        try {
            policy.requestManual()
            policy.reconcile(true, true, false, false)
            policy.reconcile(true, true, false, true)
            val result = policy.withBenchmarkModel(selected, other, Engine::unloadAndWait) {
                assertEquals(WarmState.COLD, selected.warmState.value)
                assertEquals(WarmState.COLD, other.warmState.value)
                other.warm()
                policy.reconcile(true, true, false, true)
                assertEquals(WarmState.COLD, selected.warmState.value)
                "complete"
            }
            assertEquals("complete", result)
            policy.reconcile(true, true, false, false)
            assertTrue(selected.retained)
            assertEquals(listOf("CPU load", "CPU unload", "QNN unload", "QNN load", "QNN unload", "CPU load"), events)
        } finally { scope.cancel() }
    }

    @Test fun cancelWaitsForTheTemporaryLeaseBeforeRestoringAutoWarmup() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val events = mutableListOf<String>()
        val selected = Engine("QNN", events)
        val other = Engine("CPU", events)
        val policy = selected.policy(scope)
        val started = CompletableDeferred<Unit>()
        try {
            policy.reconcile(true, true, true, false)
            val benchmark = launch {
                policy.reconcile(true, true, true, true)
                try {
                    policy.withBenchmarkModel(selected, other, Engine::unloadAndWait) {
                        other.warm()
                        started.complete(Unit)
                        awaitCancellation()
                    }
                } finally {
                    policy.reconcile(true, true, true, false)
                }
            }
            withTimeout(3_000) { started.await(); benchmark.cancelAndJoin() }
            assertTrue(benchmark.isCancelled)
            assertEquals(WarmState.COLD, other.warmState.value)
            assertEquals(WarmState.READY, selected.warmState.value)
            assertEquals(listOf("QNN load", "QNN unload", "CPU unload", "CPU load", "CPU unload", "QNN load"), events)
        } finally { scope.cancel() }
    }

    @Test fun leavingTheForegroundDuringAFailedBenchmarkDoesNotRestoreManualWarmup() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val events = mutableListOf<String>()
        val selected = Engine("CPU", events)
        val other = Engine("QNN", events)
        val policy = selected.policy(scope)
        try {
            policy.requestManual()
            policy.reconcile(true, true, false, false)
            val error = runCatching {
                policy.withBenchmarkModel(selected, other, Engine::unloadAndWait) {
                    other.warm()
                    policy.reconcile(false, true, false, true)
                    error("inference failed")
                }
            }.exceptionOrNull()
            assertEquals("inference failed", error?.message)
            policy.reconcile(false, true, false, false)
            policy.reconcile(true, true, false, false)
            assertFalse(selected.retained)
            assertEquals(WarmState.COLD, selected.warmState.value)
            assertEquals(WarmState.COLD, other.warmState.value)
        } finally { scope.cancel() }
    }

    @Test fun cancellationDuringTeardownDoesNotPublishTheResult() = runBlocking {
        val events = mutableListOf<String>()
        val selected = Engine("CPU", events)
        val other = Engine("QNN", events)
        val policy = selected.policy(this)
        var published = false
        val benchmark = launch {
            val job = coroutineContext.job
            policy.withBenchmarkModel(selected, other, Engine::unloadAndWait) {
                other.warm()
                other.onUnload = { job.cancel() }
            }
            published = true
        }
        benchmark.join()
        assertTrue(benchmark.isCancelled)
        assertEquals(WarmState.COLD, other.warmState.value)
        assertFalse(published)
    }

    @Test fun benchmarkingTheSelectedBackendDoesNotUnloadItsSuccessfulResult() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val events = mutableListOf<String>()
        val selected = Engine("CPU", events)
        val policy = selected.policy(scope)
        try {
            policy.reconcile(true, true, true, false)
            policy.reconcile(true, true, true, true)
            policy.withBenchmarkModel(selected, selected, Engine::unloadAndWait) { selected.warm() }
            policy.reconcile(true, true, true, false)
            assertEquals(listOf("CPU load", "CPU unload", "CPU load"), events)
        } finally { scope.cancel() }
    }

    @Test fun textOnlyRunLeavesSpeechWarmAndReleasesTheAlternativeTranslator() = runBlocking {
        val events = mutableListOf<String>()
        val speech = Engine("ASR", events)
        val selected = Engine("Q4", events)
        val other = Engine("Q3", events)
        speech.warm()
        selected.warm()
        speech.policy(this).withBenchmarkModel(speech, null, Engine::unloadAndWait) {
            selected.policy(this).withBenchmarkModel(selected, other, Engine::unloadAndWait) {
                assertEquals(WarmState.COLD, selected.warmState.value)
                other.warm()
                assertEquals(WarmState.READY, speech.warmState.value)
            }
        }
        assertEquals(WarmState.READY, speech.warmState.value)
        assertEquals(WarmState.COLD, other.warmState.value)
        assertEquals(listOf("ASR load", "Q4 load", "Q4 unload", "Q3 unload", "Q3 load", "Q3 unload"), events)
    }

    @Test fun cancellationDrainsBothTemporaryModelsBeforeCompletion() = runBlocking {
        val events = mutableListOf<String>()
        val asr = Engine("ASR", events)
        val mt = Engine("MT", events)
        val otherAsr = Engine("GPU", events)
        val otherMt = Engine("NPU", events)
        val ready = CompletableDeferred<Unit>()
        val job = launch {
            asr.policy(this).withBenchmarkModel(asr, otherAsr, Engine::unloadAndWait) {
                mt.policy(this).withBenchmarkModel(mt, otherMt, Engine::unloadAndWait) {
                    otherAsr.warm()
                    otherMt.warm()
                    ready.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        withTimeout(3_000) { ready.await(); job.cancelAndJoin() }
        assertEquals(WarmState.COLD, otherAsr.warmState.value)
        assertEquals(WarmState.COLD, otherMt.warmState.value)
        assertEquals(listOf("NPU unload", "GPU unload"), events.takeLast(2))
    }

    @Test fun failedRunsAndLocalTestsOnACloudRouteReleaseTheSelectedHandle() = runBlocking {
        val events = mutableListOf<String>()
        val model = Engine("MT", events)
        val policy = model.policy(this)
        val failure = runCatching {
            policy.withBenchmarkModel(model, model, Engine::unloadAndWait) {
                model.warm()
                error("failed after loading")
            }
        }.exceptionOrNull()
        assertEquals("failed after loading", failure?.message)
        assertEquals(WarmState.COLD, model.warmState.value)
        policy.withBenchmarkModel(model, model, Engine::unloadAndWait, keepSelected = false) { model.warm() }
        assertEquals(WarmState.COLD, model.warmState.value)
        assertEquals(listOf("MT unload", "MT load", "MT unload") + listOf("MT unload", "MT load", "MT unload"), events)
    }

    @Test fun translatorCanPrepareAgainWhenCancelledBeforeItsFirstRound() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val events = mutableListOf<String>()
        val translator = Engine("MT", events)
        val policy = translator.policy(scope)
        val unloaded = CompletableDeferred<Unit>()
        try {
            policy.reconcile(true, true, true, false)
            policy.reconcile(true, true, true, true)
            val benchmark = launch {
                policy.unloadForBenchmark(translator::unloadAndWait)
                unloaded.complete(Unit)
                awaitCancellation()
            }
            withTimeout(3_000) { unloaded.await(); benchmark.cancelAndJoin() }
            policy.reconcile(true, true, true, false)
            assertEquals(listOf("MT load", "MT unload", "MT load"), events)
        } finally { scope.cancel() }
    }

    @Test fun disablingAutoAfterManualPreparationReleasesThePreviousManualHold() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var retained = false
        val warmup = Warmup(scope, { retained = it }, {})
        try {
            warmup.requestManual()
            warmup.reconcile(true, true, false, false)
            assertTrue(retained)
            warmup.reconcile(true, true, true, false)
            warmup.reconcile(true, true, false, false)
            assertFalse(retained)
        } finally { scope.cancel() }
    }

    @Test fun defaultDoesNoWorkAndManualRetentionEndsOnExit() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var retained = false
        var attempts = 0
        val warmup = Warmup(scope, { retained = it }, { attempts++ })
        try {
            repeat(2) { warmup.reconcile(true, true, false, false) }
            assertEquals(0, attempts)
            assertFalse(retained)
            warmup.requestManual()
            repeat(2) { warmup.reconcile(true, true, false, false) }
            assertEquals(1, attempts)
            assertTrue(retained)
            warmup.reconcile(false, true, false, false)
            assertFalse(retained)
            warmup.reconcile(true, true, false, false)
            assertEquals(1, attempts)
        } finally { scope.cancel() }
    }

    @Test fun autoWaitsForInstallAndYieldsForActualWork() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var retained = false
        var attempts = 0
        var canceled = 0
        val warmup = Warmup(scope, { retained = it }, {
            attempts++
            try { awaitCancellation() } finally { canceled++ }
        })
        try {
            warmup.reconcile(true, false, true, false)
            warmup.reconcile(true, true, true, true)
            assertEquals(0, attempts)
            warmup.reconcile(true, true, true, false)
            assertEquals(1, attempts)
            assertTrue(retained)
            warmup.reconcile(true, true, true, true)
            assertEquals(1, canceled)
            warmup.reconcile(true, true, true, false)
            assertEquals(2, attempts)
            warmup.clear()
            assertEquals(2, canceled)
            assertFalse(retained)
        } finally { scope.cancel() }
    }

    @Test fun failureDoesNotRetryUntilPreferenceOrAvailabilityChanges() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var attempts = 0
        val warmup = Warmup(scope, {}, { attempts++; error("unavailable") })
        try {
            repeat(3) { warmup.reconcile(true, true, true, false) }
            assertEquals(1, attempts)
            warmup.reconcile(true, true, false, false)
            warmup.reconcile(true, true, true, false)
            assertEquals(2, attempts)
        } finally { scope.cancel() }
    }
}
