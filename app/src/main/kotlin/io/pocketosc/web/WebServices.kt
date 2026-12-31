package io.pocketosc.web

import androidx.compose.runtime.*
import io.pocketosc.PocketSession
import io.pocketosc.extensions.*
import io.pocketosc.online.ModelRoute
import io.pocketosc.online.model
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import org.json.JSONArray
import org.json.JSONObject

/** A token for a specific choice on the host. Its value reveals nothing about the
 * account, endpoint, file path or device identity used to validate that choice. */
internal class WebRevision {
    private var seen: Any? = null
    private var ticket = ""
    fun issue(value: Any): String {
        if (value != seen) {
            seen = value
            ticket = UUID.randomUUID().toString()
        }
        return ticket
    }
    fun clear() { seen = null; ticket = "" }
}

internal const val WEB_REVIEW = "设置或授权已变化，请刷新后重新确认。"
internal const val WEB_SECURE = "请使用 HTTPS 或本机回环地址，并在应用的网页控制中授权。"

internal fun Boolean.extensionTask() = if (this) ExtensionTask.SPEECH else ExtensionTask.TRANSLATION

/** Never serialize a route. Only its presentation fields cross the control socket. */
internal data class WebEngine(
    val route: ModelRoute, val kind: String, val label: String, val revision: Any?,
) {
    val remote get() = kind == "cloud" || kind == "shared" || kind == "lan"
    fun summary() = JSONObject().put("kind", kind).put("label", label)
}

internal class WebServices(private val host: PocketSession, scope: CoroutineScope) {
    private val sharing = WebSharing(host, scope)
    private val sensors = WebHeart(host)
    private val library = WebExtensions(host, scope)
    val removal = WebRemoval(host, scope)
    val benchmarks = WebBenchmarks(host, scope)
    private val manual = WebRevision()
    private val speechOptions = WebRevision()
    private val textOptions = WebRevision()
    private val routes get() = host.routes
    private var accountsRevision = -1L
    private var profiles = emptyMap<Boolean, List<io.pocketosc.online.OnlineProfile>>()

    private fun configured(speech: Boolean): List<io.pocketosc.online.OnlineProfile> {
        if (routes.accounts.editing) return emptyList()
        if (accountsRevision != routes.accountsRevision) {
            profiles = listOf(true, false).associateWith(routes::available)
            accountsRevision = routes.accountsRevision
        }
        return profiles[speech].orEmpty()
    }

    fun routesChanged() {
        manual.clear()
        speechOptions.clear()
        textOptions.clear()
    }
    var allowed by mutableStateOf(false)
        private set
    var heartAllowed by mutableStateOf(false)
        private set

    fun grant(enable: Boolean) {
        if (enable == allowed || enable && !host.remote.enabled()) return
        allowed = enable
        accountsRevision = -1
        profiles = emptyMap()
        routesChanged()
        host.webMicrophone.serviceGrantChanged()
        if (!enable) {
            if (routes.cloud(false) || routes.lan(false)) host.chat.revokeWebTranslation()
            sharing.close()
            library.stopSharing()
        }
    }

    fun modelGrantChanged() {
        routesChanged()
        library.close()
        removal.close()
        benchmarks.close()
    }

    fun grantHeart(enable: Boolean) {
        if (enable == heartAllowed || enable && !host.remote.enabled()) return
        heartAllowed = enable
        if (!enable) sensors.close()
    }

    fun close() {
        grant(false)
        grantHeart(false)
        routesChanged()
    }

    private fun describe(speech: Boolean, route: ModelRoute): WebEngine? = with(host) {
        when (route) {
            ModelRoute.Local -> WebEngine(route, "local",
                if (speech) offline.speechLabel else offline.textLabel,
                if (speech) speechBackend to offline.speechDevice else offline.textModel to offline.textDevice)
            is ModelRoute.Cloud -> WebEngine(route, "cloud",
                route.profile.provider.title + " · " + route.profile.model(speech), routes.accountsRevision)
            is ModelRoute.Shared -> WebEngine(route, "shared",
                route.peer.offer.label(speech) + " · " + route.peer.address, route.peer)
            is ModelRoute.Extension -> {
                val record = route.record ?: return null
                if (!extensions.supports(route.id, speech.extensionTask())) return null
                if (route.lan) {
                    val device = lanExtensionDiscovery.devices.singleOrNull { it.routeId == route.id } ?: return null
                    WebEngine(route, "lan", record.manifest.name + " · " + record.endpoint, device)
                } else {
                    val state = extensionPackages.state(route.id) ?: return null
                    if (!extensionPackages.available(record)) return null
                    val config = state.installed.info.config
                    val local = config is ProviderConfig.Offline || config is ProviderConfig.Dictionary
                    if (local == route.cloud || local && ExtensionRuntime.OFFLINE !in record.manifest.runtimes)
                        return null
                    val language = state.selected?.language?.let { " · $it" }.orEmpty()
                    WebEngine(route, if (local) "extension" else "cloud", record.manifest.name + language,
                        state.installed.revision to state.selected?.language)
                }
            }
        }
    }

    fun selection(speech: Boolean, secure: Boolean): WebEngine? {
        val engine = describe(speech, routes.current(speech)) ?: return null
        if (engine.remote && (!secure || !allowed || !host.lanGranted || routes.accounts.editing)) return null
        return engine
    }

    private fun manualTicket(engine: WebEngine) = manual.issue(listOf(engine,
        host.chat.translationLanguage, host.chat.showOriginal, host.osc.target))

    /** Plain drafts have no upload side effects. A post or a live edit that may
     * leave this host must still match the route the user actually confirmed. */
    fun manualError(q: JSONObject, secure: Boolean, upload: Boolean): String? {
        if (upload && q.has("serviceTicket") && !routes.cloud(false) && !routes.lan(false)) return WEB_REVIEW
        if (routes.local(false)) return null
        val engine = selection(false, secure) ?: return WEB_SERVICE_UNAVAILABLE
        if (upload && engine.remote && (q.opt("serviceConfirmed") != true ||
                q.opt("serviceTicket") != manualTicket(engine))) return WEB_REVIEW
        return null
    }

    private fun choices(speech: Boolean): List<WebEngine> = buildList {
        add(checkNotNull(describe(speech, ModelRoute.Local)))
        if (allowed) {
            for (profile in configured(speech)) describe(speech, ModelRoute.Cloud(profile))?.let(::add)
            host.sharing.client?.peer?.takeIf { it.offer.available(speech) }?.let {
                describe(speech, ModelRoute.Shared(it))?.let(::add)
            }
        }
        for (record in host.extensions.installed) {
            val choice = describe(speech, ModelRoute.Extension(record.routeId, record)) ?: continue
            if (if (choice.remote) allowed else host.webModelControl) add(choice)
        }
    }

    private fun menu(speech: Boolean, secure: Boolean): JSONObject {
        val current = routes.current(speech)
        val active = selection(speech, secure)
        val json = active?.summary() ?: JSONObject().put("kind", "unavailable")
        json.put("usable", active != null)
        if (!speech && active?.remote == true) json.put("serviceTicket", manualTicket(active))
        if (!secure || !allowed && !host.webModelControl) return json
        val options = choices(speech)
        val revision = if (speech) speechOptions else textOptions
        return json.put("ticket", revision.issue(listOf(allowed, host.webModelControl, current, options)))
            .put("choices", JSONArray(options.map { it.summary().put("selected", current == it.route) }))
    }

    private val editable get() = routes.editable && !host.extensionPackages.busy && !host.extensionSharing.active

    private fun select(q: JSONObject): String? {
        val speech = q.opt("speech") as? Boolean ?: return WEB_REVIEW
        if (!editable || q.opt("confirmed") != true || q.opt("ticket") != menu(speech, true).optString("ticket"))
            return WEB_REVIEW
        val choice = choices(speech).getOrNull(q.opt("index") as? Int ?: return WEB_REVIEW) ?: return WEB_REVIEW
        if (choice.remote && (!allowed || !host.lanGranted)) return WEB_SECURE
        val accepted = when (val route = choice.route) {
            ModelRoute.Local -> routes.select(speech, null)
            is ModelRoute.Cloud -> routes.select(speech, route.profile)
            is ModelRoute.Shared -> host.useSharedModels(route.peer, speech, !speech)
            is ModelRoute.Extension -> host.selectExtension(speech.extensionTask(), route.id)
        }
        return if (accepted) null else WEB_MODEL_UNAVAILABLE
    }

    fun state(secure: Boolean, language: String, detail: String): JSONObject {
        val json = JSONObject().put("secure", secure).put("allowed", allowed && secure)
            .put("heartAllowed", heartAllowed && secure).put("editable", editable)
            .put("asr", menu(true, secure)).put("mt", menu(false, secure))
        if (secure && allowed) json.put("sharing", sharing.state())
        if (secure && heartAllowed) json.put("heart", sensors.state(language))
        if (secure && host.webModelControl) {
            if (detail == "extensions") json.put("extensions", library.state(language))
            if (detail == "benchmark") json.put("benchmark", benchmarks.state())
        }
        return json
    }

    fun request(action: String, q: JSONObject, secure: Boolean): String? {
        if (!secure) return WEB_SECURE
        return when {
            action == "selectService" && (allowed || host.webModelControl) -> select(q)
            action == "modelSharing" && allowed -> sharing.request(q)
            action == "heartControl" && heartAllowed -> sensors.request(q)
            action == "extensionControl" && host.webModelControl -> library.request(q)
            action == "benchmarkControl" && host.webModelControl -> benchmarks.request(q)
            else -> WEB_SECURE
        }
    }
}
