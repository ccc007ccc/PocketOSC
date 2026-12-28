package io.pocketosc.components

import android.app.Application
import android.content.Intent
import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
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
    val engineArchive = runtimes.firstNotNullOfOrNull { it.files.first().engine }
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

    fun missingEngines(roots: Collection<String>) = roots.flatMap(catalog::plan).distinct().filter {
        catalog[it].files.first().engine != null && !this[it].installed
    }

    fun pendingPlan(roots: Collection<String>): Map<String, Long> =
        roots.flatMap(catalog::plan).distinct().filterNot { this[it].installed }.associateWith { this[it].ownBytes }

    /** A PocketOSC adapter or an already downloaded QNN file needs no new vendor transfer. */
    fun needsQnnLicense(plan: Iterable<String>) = plan.any {
        (it == "qnn" || it.startsWith("qnn-v")) && this[it].ownBytes < catalog[it].transferBytes
    }

    /** A content URI selected on the phone is an input only. The app never
     * persists it, sends it over OSC, or accepts a user-specified executable path. */
    suspend fun installWithEngineFile(ids: Collection<String>, uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Unsupported source")
        return installWithEngineFile(ids) { app.contentResolver.openInputStream(uri) ?: throw IOException("Unavailable") }
    }

    internal suspend fun installWithEngineFile(ids: Collection<String>, open: () -> java.io.InputStream): Boolean {
        val archive = engineArchive ?: return false
        val roots = ids.toList()
        val confirmed = pendingPlan(roots)
        if (confirmed.keys.none { catalog[it].files.first().engine != null }) return false
        val input = withContext(Dispatchers.IO) { open().use { EngineInput.read(archive, it) } }
        // An external document provider can take arbitrarily long. Re-check the
        // accepted file set before any queued operation is allowed to use network.
        return withContext(Dispatchers.Main.immediate) {
            confirmed.acceptsProgress(pendingPlan(roots)) && queue.downloadAll(roots, input)
        }
    }

    fun downloadProgress(): DownloadProgress? {
        val roots = requested
        if (roots.isEmpty()) return null
        val plan = roots.flatMap(catalog::plan).distinct()
        val percent = (plan.sumOf { this[it].ownBytes } * 100 / plan.sumOf { catalog[it].transferBytes }).toInt()
        // A request stays active through verification and atomic installation.
        return DownloadProgress(roots.joinToString("、") { catalog[it].title }, percent.coerceIn(0, 99))
    }
    fun pauseAll() = queue.pauseAll()
    fun dependencies(id: String) = catalog.plan(id).dropLast(1).joinToString(" · ") { catalog[it].title }
    fun download(id: String) = queue.download(id)
    fun downloadAll(ids: Collection<String>) = queue.downloadAll(ids)
    fun pause(id: String) = queue.pause(id)
    fun cancel(id: String) = queue.pause(id, discard = true)
    fun remove(id: String) = queue.remove(id)
}

/** A parallel transfer may advance, but losing staged bytes invalidates the quoted download. */
internal fun Map<String, Long>.acceptsProgress(current: Map<String, Long>): Boolean =
    size == current.size && all { (id, bytes) -> bytes in 0L..(current[id] ?: -1L) }

internal data class DownloadEstimate(val cost: InstallCost, val required: Long, val free: Long) {
    val sufficient get() = free >= required
}
