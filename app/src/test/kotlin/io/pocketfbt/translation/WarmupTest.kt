package io.pocketfbt.translation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WarmupTest {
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
