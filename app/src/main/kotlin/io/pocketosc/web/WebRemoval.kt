package io.pocketosc.web

import io.pocketosc.PocketSession
import kotlinx.coroutines.*
import org.json.JSONObject

/** An unload can take longer than an HTTP request. Re-check the grant again
 * when the engine releases the component, immediately before committing removal. */
internal class WebRemoval(private val host: PocketSession, private val scope: CoroutineScope) {
    private var job: Job? = null
    private var current: String? = null
    private var failed: String? = null
    private val tickets = mutableMapOf<String, WebRevision>()

    private fun ticket(id: String): String {
        val state = host.components[id]
        return tickets.getOrPut(id) { WebRevision() }.issue(listOf(state.phase, state.disk, state.installed,
            host.offline.speechBackend, host.offline.textModel, host.offline.speechDevice, host.offline.textDevice))
    }

    fun describe(id: String, row: JSONObject) {
        if (host.offline.canRemoveOfflineModel(id)) row.put("removeTicket", ticket(id))
        else tickets.remove(id)
        row.put("removing", current == id).put("removeFailed", failed == id)
    }

    fun request(id: String, q: JSONObject): String? {
        if (current != null || !host.offline.canRemoveOfflineModel(id)) return WEB_MODEL_UNAVAILABLE
        if (q.opt("removeTicket") != ticket(id)) return WEB_REVIEW
        tickets.remove(id)
        val owner = Any()
        operation = owner
        current = id
        failed = null
        job = scope.launch {
            try {
                val success = host.offline.removeOfflineModel(id) { operation === owner && host.webModelControl }
                if (!success && operation === owner) failed = id
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (operation === owner) failed = id
            } finally {
                if (operation === owner) current = null
            }
        }
        return null
    }

    private var operation: Any? = null

    fun close() {
        operation = null
        job?.cancel()
        job = null
        tickets.clear()
        failed = null
        current = null
    }
}
