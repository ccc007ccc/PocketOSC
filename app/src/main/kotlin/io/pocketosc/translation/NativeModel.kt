package io.pocketosc.translation

import io.pocketosc.components.ComponentFiles
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class WarmState { COLD, LOADING, WARMING, READY, FAILED }

/** Teardown may run in an idle job with no caller to catch driver errors.
 * Preserve an earlier inference error when both operations fail. */
internal inline fun closeNative(failure: Throwable?, close: () -> Unit): Boolean = try {
    close()
    true
} catch (cleanup: Throwable) {
    if (cleanup !is Exception && cleanup !is LinkageError) throw cleanup
    if (cleanup !== failure) failure?.addSuppressed(cleanup)
    false
}

/**
 * One serial native context. The component lease outlives every JNI call, including close.
 * A cancelled preview may leave a loaded handle for the next request. Engines reset
 * request state at the start of each inference. A native failure always drops the handle.
 */
internal class NativeModel<Handle : Any>(
    private val owner: CoroutineScope,
    private val acquire: () -> ComponentFiles,
    private val open: (ComponentFiles) -> Handle,
    private val close: (Handle) -> Unit,
    private val idleMs: Long = 60_000L,
) {
    private val mutex = Mutex()
    private var handle: Handle? = null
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

    private fun load(): Handle {
        handle?.let { return it }
        state.value = WarmState.LOADING
        val files = acquire()
        try {
            owner.ensureActive()
            val opened = open(files)
            // JNI adapters report a failed open as a null native pointer. ORT
            // returns a managed session object and throws on failure.
            check(opened !is Long || opened != 0L) { "Unable to initialize offline model" }
            handle = opened
            lease = files
            return opened
        } finally {
            if (handle == null) files.close()
        }
    }

    private fun release(failure: Throwable? = null) {
        val previous = handle
        handle = null
        var next = WarmState.FAILED
        try {
            val closed = previous == null || closeNative(failure) { close(previous) }
            if (closed && failure == null) next = WarmState.COLD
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

    private fun shouldExpire() = handle != null && (!retained || state.value != WarmState.READY)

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

    suspend fun warm(block: suspend (Handle) -> Unit) {
        execute(preparing = true, block)
    }

    suspend fun <T : Any> run(block: suspend (Handle) -> T): T =
        checkNotNull(execute(preparing = false, block))

    private suspend fun <T : Any> execute(preparing: Boolean, block: suspend (Handle) -> T): T? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                owner.ensureActive()
                ensureActive()
                val ready = state.value == WarmState.READY
                if (preparing && ready) return@withLock null
                idle?.cancel()
                try {
                    val active = load()
                    owner.ensureActive()
                    ensureActive()
                    if (!ready) state.value = WarmState.WARMING
                    val value = block(active)
                    owner.ensureActive()
                    ensureActive()
                    state.value = WarmState.READY
                    value
                } catch (e: CancellationException) {
                    if (!ready) state.value = WarmState.COLD
                    throw e
                } catch (failure: Throwable) {
                    release(failure)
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
