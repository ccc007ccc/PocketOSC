package io.pocketosc.online

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal val OnlineException.temporary: Boolean
    get() = reason == OnlineError.NETWORK || reason == OnlineError.TIMEOUT || reason == OnlineError.SERVER

/** The transport and the caller can both expire after a server has answered.
 * Keep the disposition for this attempt only, so neither deadline replays it. */
internal class OnlineAttempt : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<OnlineAttempt>
    @Volatile var deadlineFailure: OnlineException? = null

    fun timedOut(): Nothing = throw (deadlineFailure ?: OnlineException(OnlineError.TIMEOUT))
}

/** One model task on the session dispatcher. Ring once until that task recovers.
 * Each attempt rebuilds its request through the same authorized adapter. Never retry an OSC send. */
internal class OnlineRetry(private val alert: () -> Unit) {
    var failing = false
        private set

    suspend fun <T : Any> run(
        budgetMs: Long = 15_000L,
        remainingMs: () -> Long = { Long.MAX_VALUE },
        retrying: () -> Unit = {},
        request: suspend () -> T,
    ): T {
        val start = System.nanoTime()
        fun left() = minOf(remainingMs(), budgetMs - (System.nanoTime() - start) / 1_000_000L)
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val remaining = left()
            if (remaining <= 0L) failOnline(OnlineError.TIMEOUT)
            // Leave room for another connection after a stalled socket, without renewing the
            // capture deadline. A short remaining window is better spent on one last attempt.
            val timeout = if (attempt == BACKOFF_MS.size || remaining < 8_000L) remaining else remaining * 3 / 5
            try {
                val state = OnlineAttempt()
                val result = withTimeoutOrNull(timeout) { withContext(state) { request() } } ?: state.timedOut()
                currentCoroutineContext().ensureActive()
                failing = false
                return result
            } catch (failure: OnlineException) {
                currentCoroutineContext().ensureActive()
                if (failure.reason == OnlineError.NO_SPEECH) {
                    failing = false
                    throw failure
                }
                if (!failing) alert()
                failing = true
                if (!failure.temporary) throw failure
                val backoff = BACKOFF_MS.getOrNull(attempt) ?: throw failure
                val wait = maxOf(backoff, failure.retryAfterMs ?: throw failure)
                if (wait > left() - 1_000L) throw failure
                retrying()
                delay(wait)
                attempt++
            }
        }
    }

    private companion object {
        val BACKOFF_MS = longArrayOf(350L, 900L)
    }
}
