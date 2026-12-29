package io.pocketosc.extensions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** In-memory registry for installed extensions. Package installation will populate this registry later. */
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

    fun register(record: ExtensionRecord): Boolean {
        if (record.manifest.apiVersion > EXTENSION_API_VERSION) return false
        if (records.any { it.routeId == record.routeId }) return false
        publish(records + record)
        return true
    }

    fun put(record: ExtensionRecord): Boolean {
        if (record.manifest.apiVersion > EXTENSION_API_VERSION) return false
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
        store.write(next.filter { it.source == ExtensionSource.PACKAGE })
        records = next
    }
}
