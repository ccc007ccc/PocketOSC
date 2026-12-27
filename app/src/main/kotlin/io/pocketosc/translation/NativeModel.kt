package io.pocketosc.translation

import io.pocketosc.components.ComponentFiles
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class WarmState { COLD, LOADING, WARMING, READY, FAILED }

/**
 * One serial native context. The component lease outlives every JNI call, including close.
 * A cancelled preview may leave a loaded handle for the next request. Both engines reset
 * request state at the start of each inference. A native failure always drops the handle.
 */
internal class NativeModel(
    private val owner: CoroutineScope,
    private val acquire: () -> ComponentFiles,
    private val open: (ComponentFiles) -> Long,
    private val close: (Long) -> Unit,
    private val idleMs: Long = 60_000L,
) {
    private val mutex = Mutex()
    private var handle = 0L
    private var lease: ComponentFiles? = null
    private var idle: Job? = null
    @Volatile private var retained = false
    private val state = MutableStateFlow(WarmState.COLD)
    val warmState = state.asStateFlow()

    init {
        // Benchmarks can be children of a different scope. Closing directly from an
        // owner completion callback could free a handle while that scope is using it.
        owner.launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    mutex.withLock { release() }
                }
            }
        }
    }

    private fun load() {
        if (handle != 0L) return
        state.value = WarmState.LOADING
        val files = acquire()
        try {
            owner.ensureActive()
            handle = open(files)
            check(handle != 0L) { "Unable to initialize offline model" }
            lease = files
        } finally {
            if (handle == 0L) files.close()
        }
    }

    private fun release(next: WarmState = WarmState.COLD) {
        val previous = handle
        handle = 0L
        try {
            if (previous != 0L) close(previous)
        } finally {
            lease?.close()
            lease = null
            state.value = next
        }
    }

    fun unload() { owner.launch { unloadAndWait() } }

    suspend fun unloadAndWait() = withContext(Dispatchers.IO) {
        mutex.withLock {
            idle?.cancel()
            idle = null
            release()
        }
    }

    fun retain(value: Boolean) {
        if (retained == value) return
        retained = value
        owner.launch(Dispatchers.IO) { mutex.withLock { scheduleIdle() } }
    }

    private fun shouldExpire() = handle != 0L && (!retained || state.value != WarmState.READY)

    private fun scheduleIdle() {
        idle?.cancel()
        idle = if (shouldExpire()) owner.launch(Dispatchers.IO) {
            delay(idleMs)
            mutex.withLock {
                ensureActive()
                if (shouldExpire()) release()
            }
        } else null
    }

    suspend fun warm(block: suspend (Long) -> Unit) {
        execute(preparing = true, block)
    }

    suspend fun <T : Any> run(block: suspend (Long) -> T): T =
        checkNotNull(execute(preparing = false, block))

    private suspend fun <T : Any> execute(preparing: Boolean, block: suspend (Long) -> T): T? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                owner.ensureActive()
                ensureActive()
                val ready = state.value == WarmState.READY
                if (preparing && ready) return@withLock null
                idle?.cancel()
                try {
                    load()
                    owner.ensureActive()
                    ensureActive()
                    if (!ready) state.value = WarmState.WARMING
                    val value = block(handle)
                    owner.ensureActive()
                    ensureActive()
                    state.value = WarmState.READY
                    value
                } catch (e: CancellationException) {
                    if (!ready) state.value = WarmState.COLD
                    throw e
                } catch (failure: Throwable) {
                    release(WarmState.FAILED)
                    // A native error may arrive after the user cancelled. Drop the damaged
                    // handle first, then let a cancelled caller finish as cancelled.
                    if (failure is Exception || failure is LinkageError) {
                        owner.ensureActive()
                        ensureActive()
                    }
                    if (failure is LinkageError) throw IllegalStateException("Native engine unavailable", failure)
                    throw failure
                } finally {
                    scheduleIdle()
                }
            }
        }
}
