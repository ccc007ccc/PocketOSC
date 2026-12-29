package io.pocketosc.updates

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Keeps update state in the session so every settings entry observes one source of truth. */
internal class ReleaseWatcher(
    private val scope: CoroutineScope,
    private val language: () -> String,
    private val onAvailableChanged: (Boolean) -> Unit,
) {
    var result by mutableStateOf<Release?>(null)
        private set
    var checking by mutableStateOf(false)
        private set
    private var job: Job? = null

    init { if (!BuildConfig.DEBUG) refresh() }

    fun refresh() {
        if (job?.isActive == true) return
        checking = true
        job = scope.launch {
            try {
                val checked = ReleaseCheck(language = language()).check(BuildConfig.VERSION_NAME)
                result = checked
                updateNotice(checked.status)?.let(onAvailableChanged)
            } finally {
                checking = false
            }
        }
    }
}

/** Errors are inconclusive and must not clear a previously confirmed update dot. */
internal fun updateNotice(status: ReleaseStatus): Boolean? = when (status) {
    ReleaseStatus.AVAILABLE -> true
    ReleaseStatus.CURRENT, ReleaseStatus.AHEAD, ReleaseStatus.UNPUBLISHED -> false
    else -> null
}
