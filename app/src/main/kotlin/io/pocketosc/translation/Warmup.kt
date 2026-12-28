package io.pocketosc.translation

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

/** Only touch the measured stage. Avoid keeping two contexts for the same task
 * resident and release temporary leases before normal inference can resume. */
internal suspend fun <Model : Any, T> Warmup.withBenchmarkModel(
    selected: Model,
    measured: Model?,
    unload: suspend (Model) -> Unit,
    keepSelected: Boolean = true,
    run: suspend () -> T,
): T {
    if (measured == null) return run()
    val temporary = measured !== selected
    var succeeded = false
    val result = try {
        unloadForBenchmark { unload(selected) }
        if (temporary) unload(measured)
        currentCoroutineContext().ensureActive()
        val value = run()
        currentCoroutineContext().ensureActive()
        succeeded = true
        value
    } finally {
        if (temporary || !keepSelected || !succeeded) withContext(NonCancellable) { unload(measured) }
    }
    // Closing the benchmark sheet can also cancel us during the final unload.
    currentCoroutineContext().ensureActive()
    return result
}
