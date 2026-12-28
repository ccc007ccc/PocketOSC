package io.pocketosc.components

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** File leases cover model initialization, async inference, and teardown, including lens changes. */
internal class ComponentRepository(
    val catalog: Catalog, root: File, legacyModels: File? = null,
    identity: FileIdentityReader?,
) {
    private val stores = catalog.components.associate { component ->
        component.id to ComponentStore(root, component, legacyModels.takeIf { component.kind == Kind.MODEL }, identity)
    }
    operator fun get(id: String) = stores.getValue(id)

    /** Includes dependency expansion once per file set, regardless of the number of roots. */
    fun estimate(roots: Collection<String>, installed: Set<String>) =
        roots.flatMap(catalog::plan).distinct().filterNot(installed::contains)
            .fold(InstallCost.NONE) { total, id -> total + this[id].cost() }
    private val users = mutableMapOf<String, Int>()
    private val removing = mutableSetOf<String>()

    @Synchronized fun reserveRemoval(id: String) = (users[id] ?: 0) == 0 && removing.add(id)
    @Synchronized fun endRemoval(id: String) { removing.remove(id) }

    /** Optional accelerator files are held for exactly the same lifetime as their model. */
    fun acquire(id: String, accelerator: String? = null): ComponentFiles {
        val ids = if (accelerator == null) catalog.plan(id)
            else (catalog.plan(id) + catalog.plan(accelerator)).distinct()
        synchronized(this) {
            check(ids.none { it in removing }) { "A required component is being removed" }
            ids.forEach { users[it] = (users[it] ?: 0) + 1 }
        }
        val lease = ComponentFiles(ids.associateWith { this[it] }) {
            synchronized(this) { ids.forEach { users[it] = users.getValue(it) - 1 } }
        }
        try {
            for (key in ids) {
                val store = this[key]
                check(store.spec.incompatibility.isEmpty() && store.verified(forLoad = true)) { "Unavailable component: $key" }
            }
            return lease
        } catch (failure: Throwable) {
            lease.close()
            if (failure is IOException) throw IllegalStateException("Cannot verify component $id", failure)
            throw failure
        }
    }
}

/** Access is limited to the resolved plan, never arbitrary paths supplied by a consumer. */
internal class ComponentFiles(private val stores: Map<String, ComponentStore>, private val release: () -> Unit) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    fun directory(id: String): File {
        check(!closed.get())
        return stores.getValue(id).installed
    }
    fun map(id: String, artifact: Artifact): ByteBuffer {
        check(!closed.get())
        try {
            return stores.getValue(id).map(artifact)
        } catch (e: IOException) { throw IllegalStateException("Model unavailable: ${artifact.name}", e) }
    }
    val runtimes get() = stores.values.map { it.spec }.filter { it.kind == Kind.RUNTIME }
    override fun close() { if (closed.compareAndSet(false, true)) release() }
}
