package io.pocketosc.web

import android.content.Context
import io.pocketosc.i18n.statusText
import io.pocketosc.network.localEndpointOrNull
import io.pocketosc.quest.AdbDiscovery
import io.pocketosc.quest.AdbService
import io.pocketosc.quest.QuestMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** The browser can reconnect paired devices. It never sees service names, GUIDs,
 * the pairing listener or code. Searches expire even when a browser disappears. */
internal class WebQuest(context: Context, private val scope: CoroutineScope, private val monitor: QuestMonitor) {
    private val discovery = AdbDiscovery(context, scope, listOf(AdbService.TLS))
    private var expiry: Job? = null
    private val devices get() = discovery.devices.filter(monitor::known)

    fun close() {
        expiry?.cancel()
        expiry = null
        discovery.stop()
    }

    fun request(action: String, q: JSONObject): String? {
        if (monitor.setup.active) return "请先在手机上完成设备选择或配对。"
        if (q.opt("ticket") != monitor.connectionId.toString() || monitor.running != (action == "disconnect"))
            return "头显连接已变化，请重新确认。"
        when (action) {
            "findPaired" -> {
                close()
                discovery.start()
                expiry = scope.launch {
                    delay(20_000)
                    discovery.stop()
                    expiry = null
                }
            }
            "connectPaired" -> {
                val device = devices.singleOrNull { it.address == q.opt("address") }
                    ?: return "此设备已离线或地址已变化，请重新选择。"
                close()
                monitor.connect(device)
            }
            "connect" -> {
                val port = q.opt("adbPort") as? Int ?: return "操作或参数无效，请检查设置。"
                val endpoint = localEndpointOrNull(q.optString("host"), port.toString())
                    ?: return "请填写 Quest 的局域网 IPv4 和有效的 ADB 端口。"
                close()
                monitor.connect(endpoint.address.hostAddress!!, endpoint.port.toString())
            }
            "disconnect" -> monitor.stop()
            else -> return "不支持的操作。"
        }
        return null
    }

    fun writeState(result: JSONObject, language: String) {
        val sample = monitor.reading
        val hardware = sample?.hardware
        val locked = monitor.setup.active
        if (locked && expiry != null) close()
        result.put("host", monitor.host).put("adbPort", monitor.port).put("running", monitor.running)
            .put("connected", monitor.fresh).put("retry", monitor.retry).put("connectionError", statusText(monitor.error, language))
            .put("adb", JSONObject().put("ticket", monitor.connectionId.toString())
                .put("locked", locked).put("encrypted", monitor.encrypted)
                .put("searching", discovery.searching).put("finding", discovery.running).put("failed", discovery.failed)
                .put("devices", if (locked) JSONArray() else JSONArray(devices.map { it.address }.distinct())))
            .put("device", hardware?.model ?: "Meta Quest").put("chips", hardware?.chips.orEmpty())
            .put("cores", hardware?.cores ?: JSONObject.NULL).put("android", hardware?.android.orEmpty())
            .put("cpu", sample?.cpu ?: JSONObject.NULL).put("gpu", sample?.gpu ?: JSONObject.NULL)
            .put("ram", sample?.ram ?: JSONObject.NULL).put("memory", sample?.memory.orEmpty())
    }
}
