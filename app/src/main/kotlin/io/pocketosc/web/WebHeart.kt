package io.pocketosc.web

import io.pocketosc.PocketSession
import io.pocketosc.heart.messageId
import org.json.JSONArray
import org.json.JSONObject

/** Use the position in a specific scan, never a Bluetooth address, as a choice. */
internal class WebHeart(private val host: PocketSession) {
    private val heart get() = host.heart
    private val revision = WebRevision()
    private var connection: Long? = null
    private val hardwareAddress = Regex("(?i)(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}")
    private val suffix = Regex("(?i)(?:^| · )[0-9a-f]{2}:[0-9a-f]{2}$")
    private fun label(value: String) = value.replace(suffix, "").replace(hardwareAddress, "").trim()
    private fun ticket() = revision.issue(listOf(heart.revision, heart.devices))

    fun state(language: String): JSONObject {
        val message = heart.status.messageId()?.let { host.webResources(language).getString(it) }.orEmpty()
        return JSONObject().put("ticket", ticket()).put("message", message)
            .put("scanning", heart.scanning).put("selected", label(heart.selected.orEmpty()))
            .put("devices", JSONArray(heart.devices.map { label(it.label) }))
    }

    fun request(q: JSONObject): String? {
        if (q.opt("ticket") != ticket()) return WEB_REVIEW
        when (q.optString("op")) {
            "scan" -> if (!heart.running && !heart.scanning) heart.scan(web = true) else return WEB_REVIEW
            "finish" -> if (heart.scanning) heart.finishScan() else return WEB_REVIEW
            "connect" -> {
                val index = q.opt("index") as? Int ?: return WEB_REVIEW
                if (q.opt("confirmed") != true) return WEB_REVIEW
                heart.connect(heart.devices.getOrNull(index) ?: return WEB_REVIEW)
                if (heart.running) connection = heart.revision
            }
            "stop" -> {
                if (!heart.running || q.opt("confirmed") != true) return WEB_REVIEW
                heart.stop()
                connection = null
            }
            else -> return WEB_REVIEW
        }
        return null
    }

    fun close() {
        heart.leavePage(web = true)
        if (connection == heart.revision && heart.running) heart.stop()
        connection = null
        revision.clear()
    }
}
