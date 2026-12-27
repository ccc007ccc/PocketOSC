package io.pocketfbt.components

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean

/** File leases cover model initialization, async inference, and teardown, including lens changes. */
internal class ComponentRepository(val catalog: Catalog, root: File, legacyModels: File? = null) {
    private val stores = catalog.components.associate { component ->
        component.id to ComponentStore(root, component, legacyModels.takeIf { component.kind == Kind.MODEL })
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

    fun acquire(id: String): ComponentFiles {
        val ids = catalog.plan(id)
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
                check(store.spec.incompatibility.isEmpty() && store.verified()) { "Unavailable component: $key" }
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
        val spec = stores.getValue(id).spec
        require(spec.kind == Kind.MODEL && artifact in spec.files)
        try {
            return File(directory(id), artifact.name).inputStream().use {
                check(it.channel.size() == artifact.bytes)
                it.channel.map(FileChannel.MapMode.READ_ONLY, 0, artifact.bytes)
            }
        } catch (e: IOException) { throw IllegalStateException("Model unavailable: ${artifact.name}", e) }
    }
    val runtimes get() = stores.values.map { it.spec }.filter { it.kind == Kind.RUNTIME }
    override fun close() { if (closed.compareAndSet(false, true)) release() }
}
