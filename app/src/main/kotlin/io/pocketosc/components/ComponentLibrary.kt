package io.pocketosc.components

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.AppComponents
import io.pocketosc.service.DownloadProgress
import io.pocketosc.service.DownloadService
import kotlinx.coroutines.*

/** Compose and web projections of the same application-wide queue. */
internal class ComponentLibrary private constructor(private val app: Application, private val repository: ComponentRepository) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val catalog = repository.catalog
    val runtimes = catalog.components.filter { it.kind == Kind.RUNTIME }
    private var states by mutableStateOf<Map<String, ComponentState>>(emptyMap())
    var backgroundLimited by mutableStateOf(false)
    private val queue = ComponentQueue(repository, scope) { updated ->
        val started = states.values.none { it.requested } && updated.values.any { it.requested }
        states = updated
        if (started) {
            backgroundLimited = false
            try { app.startForegroundService(Intent(app, DownloadService::class.java)) }
            catch (_: RuntimeException) { backgroundLimited = true }
        }
    }
    init {
        states = queue.states
    }
    companion object {
        private var instance: ComponentLibrary? = null
        @Synchronized fun get(app: Application): ComponentLibrary = instance
            ?: ComponentLibrary(app, AppComponents.get(app)).also { instance = it }
    }

    operator fun get(id: String) = states.getValue(id)
    val checking get() = states.values.any { it.phase == Phase.CHECKING }
    val disk get() = states.values.sumOf { it.disk }
    val requested get() = states.filterValues { it.requested }.keys
    suspend fun estimate(roots: Collection<String>): DownloadEstimate {
        val installed = states.filterValues { it.installed }.keys
        val active = requested
        return withContext(Dispatchers.IO) {
            val cost = repository.estimate(roots, installed)
            val reserved = if (active.isEmpty()) cost else repository.estimate(roots + active, installed)
            DownloadEstimate(cost, maxOf(cost.peak, reserved.peak), app.noBackupFilesDir.availableDownloadBytes())
        }
    }

    fun downloadProgress(): DownloadProgress? {
        val roots = requested
        if (roots.isEmpty()) return null
        val plan = roots.flatMap(catalog::plan).distinct()
        val percent = (plan.sumOf { this[it].ownBytes } * 100 / plan.sumOf { catalog[it].transferBytes }).toInt()
        return DownloadProgress(roots.joinToString("、") { catalog[it].title }, percent.coerceIn(0, 100))
    }
    fun pauseAll() = queue.pauseAll()
    fun dependencies(id: String) = catalog.plan(id).dropLast(1).joinToString(" · ") { catalog[it].title }
    fun download(id: String) = queue.download(id)
    fun downloadAll(ids: Collection<String>) = queue.downloadAll(ids)
    fun pause(id: String) = queue.pause(id)
    fun cancel(id: String) = queue.pause(id, discard = true)
    fun remove(id: String) = queue.remove(id)
}

internal data class DownloadEstimate(val cost: InstallCost, val required: Long, val free: Long) {
    val sufficient get() = free >= required
}
