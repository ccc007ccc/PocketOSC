package io.pocketfbt.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal interface OfflineRecognizer : Recognizer {
    val warmState: StateFlow<WarmState>
    fun retainWarm(value: Boolean)
    suspend fun warm()
    suspend fun unloadAndWait()
}

/** Foreground policy. An automatic attempt runs once per availability period. */
internal class Warmup(
    private val scope: CoroutineScope,
    private val retain: (Boolean) -> Unit,
    private val prepare: suspend () -> Unit,
) {
    private var attempted = false
    private var manual = false
    private var job: Job? = null

    fun requestManual() { manual = true; attempted = false }

    fun clear() { reconcile(foreground = false, available = false, auto = false, blocked = false) }

    fun cancelPreparation() {
        if (job?.isActive == true) attempted = false
        job?.cancel()
        job = null
    }

    /** Called while normal inference is blocked. Keep the manual request alive,
     * but allow a new preparation if the benchmark exits before this model is ready. */
    suspend fun unloadForBenchmark(unload: suspend () -> Unit) {
        cancelPreparation()
        attempted = false
        unload()
    }

    fun reconcile(foreground: Boolean, available: Boolean, auto: Boolean, blocked: Boolean) {
        if (!foreground || !available || auto) manual = false
        val wanted = foreground && available && (auto || manual)
        retain(wanted)
        if (!wanted || blocked) {
            if (!wanted) attempted = false
            cancelPreparation()
            return
        }
        if (job?.isActive == true || attempted) return
        attempted = true
        job = scope.launch(start = CoroutineStart.LAZY) {
            try { prepare() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { /* Model state is shown in settings. */ }
        }.also { it.start() }
    }
}

/** Testing an alternative recognizer must not make both large contexts resident.
 * Keep the benchmark exclusive until the temporary lease is fully released. */
internal suspend fun <T> Warmup.withBenchmarkRecognizer(
    selected: OfflineRecognizer, measured: OfflineRecognizer, run: suspend () -> T,
): T {
    val temporary = measured !== selected
    val result = try {
        unloadForBenchmark(selected::unloadAndWait)
        if (temporary) measured.unloadAndWait()
        run()
    } finally {
        if (temporary) withContext(NonCancellable) { measured.unloadAndWait() }
    }
    // Closing the benchmark sheet can also cancel us during the final unload.
    currentCoroutineContext().ensureActive()
    return result
}
