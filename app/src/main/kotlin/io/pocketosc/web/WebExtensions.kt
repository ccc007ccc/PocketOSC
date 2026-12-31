package io.pocketosc.web

import io.pocketosc.BuildConfig
import io.pocketosc.PocketSession
import io.pocketosc.extensions.*
import io.pocketosc.extension.offline.ModelPack
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** The web UI may select a catalog already configured by the app. It cannot
 * supply package URLs, local paths, provider configuration or account data. */
internal class WebExtensions(private val host: PocketSession, private val scope: CoroutineScope) {
    private val packages get() = host.extensionPackages
    private val registry get() = host.extensions
    private val indexes get() = host.extensionIndexes
    private val sharing get() = host.extensionSharing
    private val revision = WebRevision()
    private var snapshot: ExtensionIndexSnapshot? = null
    private var cachedRevision = -1L
    private var loading: Job? = null
    private var failed = false
    private var owned: Any? = null
    private val editable get() = host.extensionRoutes.editingAllowed && !packages.busy

    fun stopSharing() {
        if (owned != null && owned === sharing.sessionId) sharing.stop()
        owned = null
    }

    fun close() {
        stopSharing()
        loading?.cancel()
        loading = null
        snapshot = null
        failed = false
        revision.clear()
    }

    private fun current(): ExtensionIndexSnapshot? = snapshot?.takeIf {
        cachedRevision == indexes.changes.value && it.sourceUrl in indexes.sources()
    }

    private fun ticket() = revision.issue(listOf(indexes.changes.value, current(), indexes.sources(),
        registry.packages.map { packages.state(it.routeId)?.installed?.revision }, packages.changing,
        packages.busy, sharing.sessionId, host.webServices.allowed, host.extensionRoutes.speech,
        host.extensionRoutes.translation))

    private fun load(source: String, refresh: Boolean) {
        failed = false
        snapshot = null
        loading = scope.launch(start = CoroutineStart.LAZY) {
            val owner = currentCoroutineContext().job
            try {
                val data = if (refresh) indexes.refresh(source)
                    else withContext(Dispatchers.IO) { indexes.cached(source) }
                ensureActive()
                if (loading === owner && source in indexes.sources()) {
                    snapshot = data
                    cachedRevision = indexes.changes.value
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (loading === owner) failed = true
            } finally {
                if (loading === owner) loading = null
            }
        }
        loading?.start()
    }

    private fun ExtensionIndexEntry.offer(source: String) =
        if (channel == ExtensionIndexChannel.ARCHIVED) ExtensionOffer.ARCHIVED
        else manifest.offer(registry.packages, BuildConfig.VERSION_NAME, source, sha256)

    private fun summary(manifest: ExtensionManifest) = JSONObject()
        .put("name", manifest.name).put("version", manifest.version).put("engine", manifest.engine)
        .put("license", manifest.license).put("author", manifest.author)
        .put("cloud", ExtensionRuntime.CLOUD in manifest.runtimes)
        .put("speech", ExtensionCapability.SPEECH_RECOGNITION in manifest.capabilities)
        .put("text", ExtensionCapability.TRANSLATION in manifest.capabilities)

    private fun ModelPack.summary() = JSONObject().put("language", language).put("size", size)

    private fun entry(item: ExtensionIndexEntry, source: String): JSONObject {
        val offer = item.offer(source)
        val packs = if (offer == ExtensionOffer.INSTALL) item.manifest.modelPacks() else emptyList()
        return summary(item.manifest).put("offer", offer.name).put("channel", item.channel.name)
            .put("size", item.sizeBytes).put("digest", item.sha256).put("verified", item.verifiedAt)
            .put("packs", JSONArray(packs.map { it.summary() }))
    }

    private fun installed(record: ExtensionRecord): JSONObject {
        val id = record.routeId
        val item = packages.state(id)
        val hosting = sharing.hosting == id
        val selected = host.routes.extension(true)?.id == id || host.routes.extension(false)?.id == id
        return summary(record.manifest).put("selected", selected)
            .put("enabled", record.status == ExtensionStatus.INSTALLED)
            .put("ready", packages.available(record)).put("preparing", packages.preparing == id)
            .put("shareable", ExtensionRuntime.LAN in record.manifest.runtimes && packages.available(record))
            .put("hosting", hosting).put("shareFailed", sharing.failed == id)
            .put("address", if (hosting && host.webServices.allowed) sharing.address else "")
            .put("packs", JSONArray(item?.installed?.info?.packs.orEmpty().map { pack ->
                pack.summary().put("installed", item != null && pack in item.models)
                    .put("selected", item?.selected == pack && item.runtime)
            }))
    }

    fun state(language: String): JSONObject {
        val sources = indexes.sources()
        val data = current()
        val notice = packages.notice
        return JSONObject().put("ticket", ticket()).put("editable", editable)
            .put("busy", packages.busy).put("cancellable", packages.cancellable)
            .put("notice", notice?.let { host.webResources(language).getString(it.messageId()) }.orEmpty())
            .put("error", notice?.error == true).put("progress", packages.progress?.percent ?: -1)
            .put("sharing", sharing.active).put("loading", loading != null).put("failed", failed)
            .put("sources", JSONArray(sources.map { it == POCKETOSC_CATALOG }))
            .put("source", sources.indexOf(data?.sourceUrl))
            .put("entries", JSONArray(data?.entries?.map { entry(it, data.sourceUrl) }.orEmpty()))
            .put("packages", JSONArray(registry.packages.map(::installed)))
    }

    fun request(q: JSONObject): String? {
        if (q.opt("ticket") != ticket()) return WEB_REVIEW
        val index = q.opt("index") as? Int ?: -1
        val op = q.optString("op")
        if (op == "cancel") {
            if (loading != null) loading?.cancel()
            else if (packages.cancellable) packages.discard() else return WEB_REVIEW
            return null
        }
        if (loading != null) return WEB_REVIEW
        if (op == "load" || op == "refresh") {
            val source = indexes.sources().getOrNull(index) ?: return WEB_REVIEW
            load(source, op == "refresh")
            return null
        }
        if (q.opt("confirmed") != true) return WEB_REVIEW
        if (op == "unshare") {
            if (!host.webServices.allowed || !sharing.active) return WEB_SECURE
            sharing.stop()
            owned = null
            return null
        }
        if (!editable) return WEB_MODEL_UNAVAILABLE
        if (op == "install") {
            val data = current() ?: return WEB_REVIEW
            val item = data.entries.getOrNull(index) ?: return WEB_REVIEW
            val offer = item.offer(data.sourceUrl)
            if (offer != ExtensionOffer.INSTALL && offer != ExtensionOffer.UPDATE ||
                sharing.hosting == item.manifest.id) return WEB_REVIEW
            val packs = if (offer == ExtensionOffer.INSTALL) item.manifest.modelPacks() else emptyList()
            val language = if (packs.isEmpty()) null else
                packs.singleOrNull { it.language == q.opt("language") }?.language ?: return WEB_REVIEW
            packages.install(item, data.sourceUrl, language)
            return null
        }
        val record = registry.packages.getOrNull(index) ?: return WEB_REVIEW
        val state = packages.state(record.routeId) ?: return WEB_REVIEW
        if (record != state.installed.record || record.routeId == sharing.hosting) return WEB_REVIEW
        when (op) {
            "toggle" -> packages.toggle(record)
            "remove" -> {
                // Never expose a previous cloud route by removing a selected override.
                if (host.routes.extension(true)?.id == record.routeId ||
                    host.routes.extension(false)?.id == record.routeId) return WEB_MODEL_UNAVAILABLE
                packages.remove(record)
            }
            "model", "deleteModel" -> {
                val pack = state.installed.info.packs.singleOrNull { it.language == q.opt("language") }
                    ?: return WEB_REVIEW
                if (op == "model") packages.installModel(record, pack)
                else if (pack in state.models) packages.deleteModel(record, pack) else return WEB_REVIEW
            }
            "share" -> {
                if (!host.webServices.allowed || !host.lanGranted) return WEB_SECURE
                if (sharing.active || !packages.available(record) ||
                    ExtensionRuntime.LAN !in record.manifest.runtimes) return WEB_REVIEW
                sharing.start(packages, record)
                if (!sharing.active) return WEB_MODEL_UNAVAILABLE
                owned = sharing.sessionId
            }
            else -> return WEB_REVIEW
        }
        return null
    }
}
