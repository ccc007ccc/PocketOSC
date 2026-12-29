package io.pocketosc.extensions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** In-memory registry for installed extensions. Package installation will populate this registry later. */
internal class ExtensionRegistry {
    var records by mutableStateOf<List<ExtensionRecord>>(emptyList())
        private set

    val installed: List<ExtensionRecord> get() = records

    fun register(record: ExtensionRecord): Boolean {
        if (record.manifest.apiVersion > EXTENSION_API_VERSION) return false
        if (records.any { it.manifest.id == record.manifest.id }) return false
        records = records + record
        return true
    }

    fun updateStatus(id: String, status: ExtensionStatus): Boolean {
        val index = records.indexOfFirst { it.manifest.id == id }
        if (index < 0) return false
        records = records.toMutableList().also { it[index] = it[index].copy(status = status) }
        return true
    }

    fun remove(id: String): Boolean {
        val next = records.filterNot { it.manifest.id == id }
        if (next.size == records.size) return false
        records = next
        return true
    }

    fun find(id: String?): ExtensionRecord? = id?.let { value -> records.firstOrNull { it.manifest.id == value } }

    fun supports(id: String, task: ExtensionTask): Boolean {
        val record = find(id) ?: return false
        if (record.status != ExtensionStatus.INSTALLED) return false
        return when (task) {
            ExtensionTask.SPEECH -> ExtensionCapability.SPEECH_RECOGNITION in record.manifest.capabilities
            ExtensionTask.TRANSLATION -> ExtensionCapability.TRANSLATION in record.manifest.capabilities
        }
    }
}
