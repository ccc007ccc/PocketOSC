package io.pocketosc.web

import io.pocketosc.PocketSession
import io.pocketosc.network.pastedEndpoint
import io.pocketosc.sharing.ModelOffer
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** Only a connection opened from the web belongs to its grant. The user can
 * also explicitly disconnect an existing session after reviewing its ticket. */
internal class WebSharing(private val host: PocketSession, private val scope: CoroutineScope) {
    private val models get() = host.sharing
    private val revision = WebRevision()
    private var owned: Any? = null
    private var search: Job? = null

    private fun stopSearch() {
        search?.cancel()
        search = null
        models.browse(false, web = true)
        host.extensionHost.browseWeb(false)
    }

    fun close() {
        stopSearch()
        if (owned != null && owned === models.sessionId) models.stop()
        owned = null
        revision.clear()
    }

    private fun ModelOffer.json() = JSONObject().put("asr", speech).put("mt", text)
    private fun ticket() = revision.issue(listOf(models.sessionId, models.address, models.client?.peer,
        models.hosting, host.shareable, models.discovery.devices, host.routes.shared))

    fun state(): JSONObject {
        val discovery = models.discovery
        val peer = models.client?.peer
        return JSONObject().put("ticket", ticket()).put("address", models.address)
            .put("searching", search != null).put("failed", discovery.failed || host.lanExtensionDiscovery.failed)
            .put("joining", models.joining).put("problem", models.problem?.name.orEmpty())
            .put("hosting", models.hosting?.json()).put("connections", models.connections)
            .put("peer", peer?.offer?.json()).put("shared", host.routes.shared)
            .put("offer", host.shareable?.takeIf { !host.routes.shared && !models.active }?.json())
            .put("devices", JSONArray(discovery.devices.map {
                JSONObject().put("name", it.name).put("address", it.address)
            }))
    }

    fun request(q: JSONObject): String? {
        val op = q.optString("op")
        if (op == "scan" || op == "finish") {
            stopSearch()
            if (op == "finish") return null
            if (!host.lanGranted) return "请先在手机上允许局域网访问。"
            if (!models.active) models.browse(true, web = true)
            host.extensionHost.browseWeb(true)
            search = scope.launch { delay(30_000); stopSearch() }
            return null
        }
        if (q.opt("ticket") != ticket() || q.opt("confirmed") != true) return WEB_REVIEW
        if (op == "stop") {
            if (!models.active) return WEB_REVIEW
            models.stop()
            owned = null
            return null
        }
        if (models.active || !host.lanGranted || !host.routes.editable) return WEB_MODEL_UNAVAILABLE
        when (op) {
            "host" -> if (!host.shareModels(host.shareable ?: return WEB_MODEL_UNAVAILABLE)) return WEB_MODEL_UNAVAILABLE
            "join" -> models.join(models.discovery.devices.getOrNull(q.opt("index") as? Int ?: return WEB_REVIEW)
                ?: return WEB_REVIEW)
            "manual" -> {
                val address = q.optString("address").trim()
                if (pastedEndpoint(address) == null) return WEB_REVIEW
                models.joinManual(address)
            }
            else -> return WEB_REVIEW
        }
        if (!models.active) return WEB_MODEL_UNAVAILABLE
        owned = models.sessionId
        stopSearch()
        return null
    }
}
