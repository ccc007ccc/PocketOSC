package io.pocketosc.extensions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Only package records survive a restart. LAN records belong to the live discovery session. */
internal interface ExtensionRecordStore {
    fun read(): List<ExtensionRecord>
    fun write(records: List<ExtensionRecord>)
}

private object EmptyExtensionRecordStore : ExtensionRecordStore {
    override fun read() = emptyList<ExtensionRecord>()
    override fun write(records: List<ExtensionRecord>) = Unit
}

internal class ExtensionRegistry(private val store: ExtensionRecordStore = EmptyExtensionRecordStore) {
    var records by mutableStateOf(store.read())
        private set

    val installed: List<ExtensionRecord> get() = records

    private fun valid(record: ExtensionRecord): Boolean {
        if (record.manifest.apiVersion != EXTENSION_API_VERSION) return false
        return when (record.source) {
            ExtensionSource.PACKAGE -> record.routeId == record.manifest.id && !record.routeId.startsWith("builtin.")
            ExtensionSource.LAN -> record.routeId.startsWith("lan:")
        }
    }

    fun register(record: ExtensionRecord): Boolean {
        if (!valid(record)) return false
        if (records.any { it.routeId == record.routeId }) return false
        publish(records + record)
        return true
    }

    fun put(record: ExtensionRecord): Boolean {
        if (!valid(record)) return false
        val index = records.indexOfFirst { it.routeId == record.routeId }
        publish(if (index < 0) records + record else records.toMutableList().also { it[index] = record })
        return true
    }

    fun updateStatus(id: String, status: ExtensionStatus): Boolean {
        val index = records.indexOfFirst { it.routeId == id }
        if (index < 0) return false
        publish(records.toMutableList().also { it[index] = it[index].copy(status = status) })
        return true
    }

    fun remove(id: String): Boolean {
        val next = records.filterNot { it.routeId == id }
        if (next.size == records.size) return false
        publish(next)
        return true
    }

    fun find(id: String?): ExtensionRecord? = id?.let { value -> records.firstOrNull { it.routeId == value } }

    fun supports(id: String, task: ExtensionTask): Boolean {
        val record = find(id) ?: return false
        if (record.status != ExtensionStatus.INSTALLED) return false
        return when (task) {
            ExtensionTask.SPEECH -> ExtensionCapability.SPEECH_RECOGNITION in record.manifest.capabilities
            ExtensionTask.TRANSLATION -> ExtensionCapability.TRANSLATION in record.manifest.capabilities
        }
    }

    private fun publish(next: List<ExtensionRecord>) {
        if (next == records) return
        val packages = next.filter { it.source == ExtensionSource.PACKAGE }
        if (packages != records.filter { it.source == ExtensionSource.PACKAGE }) store.write(packages)
        records = next
    }
}
