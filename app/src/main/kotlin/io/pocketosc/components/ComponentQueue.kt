package io.pocketosc.components

import kotlinx.coroutines.*
import java.io.IOException
import java.net.UnknownHostException

internal enum class Phase { CHECKING, MISSING, QUEUED, DOWNLOADING, RETRYING, PAUSING, VERIFYING, READY, REMOVING, FAILED, UNSUPPORTED }

internal data class ComponentState(
    val phase: Phase, val bytes: Long, val total: Long, val disk: Long, val ownBytes: Long,
    val speed: Long = 0, val detail: String = "", val error: String = "",
    val requiredBy: String = "", val requested: Boolean = false, val installed: Boolean = false,
    val resumable: Boolean = false
) {
    val busy get() = when (phase) {
        Phase.QUEUED, Phase.DOWNLOADING, Phase.RETRYING, Phase.PAUSING, Phase.VERIFYING -> true
        else -> false
    }
    val ready get() = phase == Phase.READY
    val canDownload get() = phase == Phase.MISSING || phase == Phase.FAILED
    val remaining get() = (total - bytes).coerceAtLeast(0)
    val canPause get() = requested && busy && phase != Phase.PAUSING
    val removable get() = !busy && phase != Phase.CHECKING && phase != Phase.REMOVING && requiredBy.isEmpty() && disk > 0
}

/** Serialized on the owner's dispatcher. Request roots share a single writer for each dependency. */
internal class ComponentQueue(
    private val repository: ComponentRepository, private val scope: CoroutineScope,
    private val parallelism: Int = 2, private val newTransfer: () -> Transfer = { Transfer() },
    private val retryDelay: Long = 1000, private val changed: (Map<String, ComponentState>) -> Unit = {}
) {
    private val catalog = repository.catalog
    private val ids = catalog.components.map { it.id }
    private val saved = ids.associateWith { Stored(0, false) }.toMutableMap()
    private val requests = linkedSetOf<String>()
    private val writers = mutableMapOf<String, Writer>()
    // A single in-memory archive may serve two dependencies. Drop it as soon as
    // both writers finish, including cancellation or failure of a preceding task.
    private val imports = mutableMapOf<String, EngineInput>()
    private val errors = mutableMapOf<String, String>()
    private val removing = mutableSetOf<String>()
    private val canceling = mutableSetOf<String>()
    private val checking = ids.toMutableSet()
    private class Writer(val transfer: Transfer, var bytes: Long) {
        var phase = Phase.DOWNLOADING
        var speed = 0L
        var stopping = false
        var retry = 0
    }
    var states = snapshot()
        private set

    init {
        require(parallelism > 0)
        // A multi-GiB speech model must not block a small, unrelated tracking model.
        // Only mutate the queue on its owner dispatcher. Limit cold scan I/O independently.
        val scan = Dispatchers.IO.limitedParallelism(2)
        for (id in ids) scope.launch {
            try {
                saved[id] = withContext(scan) { repository[id].inspect() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors[id] = explain(e)
            }
            checking.remove(id)
            reconcile()
        }
    }

    fun pauseAll() {
        // Do not start queued jobs in between individual pauses.
        requests.clear()
        writers.values.forEach(::stop)
        publish()
    }

    fun download(id: String) = downloadAll(listOf(id))

    /** Admit a set of roots together. Never start half of a rejected batch. */
    fun downloadAll(roots: Collection<String>, input: EngineInput? = null): Boolean {
        val ids = roots.distinct()
        if (ids.isEmpty() || ids.any { states[it]?.canDownload != true }) return false
        val plan = ids.flatMap(catalog::plan).distinct()
        if (plan.any { it in checking || it in removing || it in canceling ||
            writers[it]?.stopping == true }) return false
        val engines = plan.filter { !saved.getValue(it).ready && catalog[it].files.first().engine != null }
        if (input != null) {
            if (engines.isEmpty() || engines.any { it in writers ||
                    catalog[it].files.any { file -> file.engine != input.archive } }) return false
            engines.forEach { imports[it] = input }
        } else if (engines.any { it !in imports && catalog[it].files.first().engine?.url == null }) return false
        errors.keys.removeAll(ids.toSet())
        requests.addAll(ids)
        reconcile()
        return true
    }

    private fun stop(writer: Writer) {
        if (writer.stopping) return
        writer.stopping = true
        writer.transfer.stop()?.let { socket -> scope.launch(Dispatchers.IO) { socket.disconnect() } }
    }

    fun pause(id: String, discard: Boolean = false): Boolean {
        if (!requests.remove(id)) return false
        for (key in catalog.plan(id)) {
            if (needed(key)) continue
            val writer = writers[key]
            if (writer != null) stop(writer)
            if (discard && !saved.getValue(key).ready && (writer != null || saved.getValue(key).bytes > 0)) {
                canceling.add(key)
                if (writer == null) erase(key, partialOnly = true)
            }
        }
        reconcile()
        return true
    }

    fun remove(id: String): Boolean {
        if (!states.getValue(id).removable || needed(id) || id in writers ||
            catalog.consumers(id).any { it in checking } || !repository.reserveRemoval(id)) return false
        erase(id, partialOnly = false)
        return true
    }

    private fun erase(id: String, partialOnly: Boolean) {
        removing.add(id)
        errors.remove(id)
        publish()
        scope.launch {
            val store = repository[id]
            try {
                saved[id] = withContext(Dispatchers.IO) {
                    if (partialOnly) store.discardPartial() else store.remove()
                    store.stored()
                }
            } catch (error: IOException) {
                errors[id] = explain(error)
                saved[id] = withContext(Dispatchers.IO) { store.stored() }
            } finally {
                removing.remove(id)
                canceling.remove(id)
                if (!partialOnly) repository.endRemoval(id)
                reconcile()
            }
        }
    }

    private fun needed(id: String) = requests.any { id in catalog.plan(it) }
    private fun pending(id: String) = catalog.plan(id).firstOrNull { !saved.getValue(it).ready }

    private fun reconcile() {
        requests.removeAll { pending(it) == null }
        // A shared dependency can fail while another root is still downloading
        // an earlier item in its plan. Stop any writer left without a request.
        for ((id, writer) in writers) if (!needed(id)) stop(writer)
        val next = requests.mapNotNull(::pending).distinct().filter { it !in writers && it !in removing }
        for (id in next.take(parallelism - writers.size)) {
            val transfer = imports[id]?.let { Transfer(it) } ?: newTransfer()
            val writer = Writer(transfer, saved.getValue(id).bytes)
            writers[id] = writer
            errors.remove(id)
            scope.launch { runWriter(id, writer) }
        }
        publish()
    }

    private suspend fun runWriter(id: String, writer: Writer) {
        val store = repository[id]
        var error = ""
        var installed: Stored? = null
        try {
            while (!writer.stopping) {
                try {
                    var baseline = writer.bytes
                    var start = System.nanoTime()
                    installed = withContext(Dispatchers.IO) {
                        store.install(writer.transfer) { bytes, verifying ->
                            val now = System.nanoTime()
                            withContext(scope.coroutineContext.minusKey(Job)) {
                                if (!writer.stopping) {
                                    if (bytes < baseline) { baseline = bytes; start = now }
                                    writer.phase = if (verifying) Phase.VERIFYING else Phase.DOWNLOADING
                                    writer.bytes = bytes
                                    if (now - start >= 250_000_000L) {
                                        writer.speed = ((bytes - baseline) * 1e9 / (now - start)).toLong()
                                        baseline = bytes
                                        start = now
                                    }
                                    publish()
                                }
                            }
                        }
                    }
                    break
                } catch (e: IOException) {
                    if (writer.stopping) break
                    if (writer.retry >= 3 || (e is DownloadError && !e.retryable)) throw e
                    writer.phase = Phase.RETRYING
                    writer.speed = 0
                    writer.retry++
                    publish()
                    val wait = retryDelay shl (writer.retry - 1)
                    var remaining = wait
                    while (remaining > 0 && !writer.stopping) {
                        delay(minOf(100L, remaining))
                        remaining -= 100L
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = explain(e) }
        val result = installed ?: withContext(Dispatchers.IO) { store.stored() }
        saved[id] = result
        writers.remove(id)
        if (!writer.stopping && !result.ready) {
            val failed = requests.filter { id in catalog.plan(it) }
            requests.removeAll(failed.toSet())
            for (root in failed + id) errors[root] = catalog[id].title + " · " + error.ifEmpty { "请重试。" }
        }
        if (id in canceling) erase(id, partialOnly = true)
        reconcile()
    }

    private fun explain(e: Throwable) = when (e) {
        is DownloadError -> e.message.orEmpty()
        is UnknownHostException -> "无法连接下载源，请检查网络后重试。"
        else -> "操作中断，请检查网络和存储空间后重试。"
    }

    private fun snapshot() = ids.associateWith { id ->
        val plan = catalog.plan(id)
        val own = saved.getValue(id)
        val isRoot = id in requests
        val key = if (isRoot) pending(id) else id
        val writer = writers[key]
        val blocked = plan.firstNotNullOfOrNull { catalog[it].incompatibility.ifEmpty { null } }
        val usedBy = catalog.consumers(id).filter { it in requests || saved.getValue(it).ready }
            .joinToString("、") { catalog[it].title }
        val phase = when {
            plan.any { it in checking } -> Phase.CHECKING
            plan.any { it in removing } -> Phase.REMOVING
            blocked != null -> Phase.UNSUPPORTED
            plan.any { writers[it]?.stopping == true } -> Phase.PAUSING
            writer != null -> writer.phase
            isRoot -> Phase.QUEUED
            pending(id) == null -> Phase.READY
            id in errors -> Phase.FAILED
            else -> Phase.MISSING
        }
        val detail = when {
            phase == Phase.RETRYING -> "网络中断 · 重试 ${writer?.retry}/3"
            phase == Phase.QUEUED -> "等待下载"
            writer != null -> catalog[key!!].title
            else -> ""
        }
        val bytes = plan.sumOf { writers[it]?.bytes ?: saved.getValue(it).bytes }
        val resumable = plan.any { !saved.getValue(it).ready && saved.getValue(it).bytes > 0 }
        // Include bytes currently being streamed without polling the filesystem on main.
        val disk = (own.disk + ((writers[id]?.bytes ?: own.bytes) - own.bytes)).coerceAtLeast(0)
        ComponentState(phase, bytes, plan.sumOf { catalog[it].transferBytes }, disk,
            writers[id]?.bytes ?: own.bytes, writer?.speed ?: 0, detail,
            blocked ?: if (phase == Phase.FAILED) errors[id].orEmpty() else "", usedBy, isRoot, own.ready, resumable)
    }

    private fun publish() {
        imports.keys.removeAll { !needed(it) || saved.getValue(it).ready }
        states = snapshot()
        changed(states)
    }
}
