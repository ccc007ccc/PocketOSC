package io.pocketosc.web

import io.pocketosc.PocketSession
import io.pocketosc.components.GGUF_HTP_RUNTIME
import io.pocketosc.components.Kind
import io.pocketosc.components.acceptsProgress
import io.pocketosc.components.modelSource
import io.pocketosc.i18n.statusText
import io.pocketosc.pose.FACE_MODEL
import io.pocketosc.pose.GLR_MODEL
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.componentId
import io.pocketosc.online.model
import io.pocketosc.translation.GgufDevice
import io.pocketosc.translation.TextModel
import io.pocketosc.translation.qnnDeviceSoc
import io.pocketosc.translation.SpeechBackend
import org.json.JSONArray
import org.json.JSONObject

private val offlineModelIds = SpeechBackend.entries.map { it.component } + TextModel.entries.map { it.component }
internal const val WEB_SERVICE_UNAVAILABLE = "请检查网页授权及所选的识别和翻译服务。"
private const val WEB_SELECT_LOCAL = "请先在「识别与翻译服务」中切回本机模型。"
internal const val WEB_MODEL_UNAVAILABLE = "模型或运行设备不可用，请检查下载与使用状态。"
private const val COMPONENT_CHANGED = "组件正在使用或状态已变化，请刷新后重试。"
private const val MODEL_PERMISSION = "请在应用的网页控制中允许管理模型和扩展。"
private const val ENGINE_FILE = "请在手机的模型中心导入与当前版本匹配的运行库 ZIP。"

// A speech or translation runtime can be requested directly, without naming a model.
private fun PocketSession.inferenceRuntime(id: String) =
    id == GGUF_HTP_RUNTIME || components.catalog[id].files.first().engine != null

private fun PocketSession.needsModelGrant(ids: List<String>) =
    !webModelControl && ids.any { it in offlineModelIds || inferenceRuntime(it) }

private fun PocketSession.needsPhoneFile(ids: List<String>) =
    components.engineArchive?.url == null && components.missingEngines(ids).isNotEmpty()

private fun PocketSession.webComponents(q: JSONObject): List<String> {
    if (q.has("captionPack")) {
        val selected = q.optJSONArray("captionPack") ?: return emptyList()
        val current = captionPack()
        if (selected.length() != current.size || current.indices.any { selected.optString(it) != current[it] })
            return emptyList()
        return current
    }
    val id = when {
        q.has("offline") -> q.optString("offline").takeIf { it in offlineModelIds }
        q.has("runtime") -> components.runtimes.find { it.id == q.optString("runtime") }?.id
        q.opt("index") == PoseModels.values().size -> FACE_MODEL
        q.opt("index") == PoseModels.values().size + 1 -> GLR_MODEL
        else -> PoseModels.values().getOrNull(q.optInt("index", -1))?.componentId
    }
    return listOfNotNull(id)
}

// JSONObject.optLong also accepts text and truncates fractions. Only accept actual
// byte counts for the exact set of missing components from the phone's catalog.
internal fun JSONObject.matchesWebPlan(current: Map<String, Long>): Boolean {
    val plan = optJSONObject("plan") ?: return false
    if (plan.length() != current.size) return false
    val confirmed = current.keys.associateWith { id ->
        val bytes = plan.opt(id) as? Number ?: return false
        if (bytes !is Int && bytes !is Long) return false
        bytes.toLong()
    }
    return confirmed.acceptsProgress(current)
}

/** A read-only quote. The download action rechecks the current selection and phone grant. */
internal suspend fun PocketSession.webEstimate(q: JSONObject): JSONObject {
    fun error(reason: String) = JSONObject().put("error", reason)
    val ids = webComponents(q)
    if (ids.isEmpty() || ids.any { !components[it].canDownload }) return error(COMPONENT_CHANGED)
    if (needsModelGrant(ids)) return error(MODEL_PERMISSION)
    if (needsPhoneFile(ids)) return error(ENGINE_FILE)
    val before = components.pendingPlan(ids)
    val estimate = components.estimate(ids)
    if (needsModelGrant(ids)) return error(MODEL_PERMISSION)
    if (needsPhoneFile(ids)) return error(ENGINE_FILE)
    val plan = components.pendingPlan(ids)
    if (webComponents(q) != ids || ids.any { !components[it].canDownload } || !before.acceptsProgress(plan))
        return error(COMPONENT_CHANGED)
    val missingRuntimes = plan.keys.filter { components.catalog[it].kind == Kind.RUNTIME }
    return JSONObject().put("title", ids.joinToString(" + ") { components.catalog[it].title })
        .put("plan", JSONObject(plan))
        .put("dependencies", JSONArray(plan.keys.filterNot { it in ids }))
        .put("runtimes", JSONArray(missingRuntimes.filterNot { it in ids }))
        .put("qnnLicense", components.needsQnnLicense(missingRuntimes))
        .put("download", estimate.cost.download).put("required", estimate.required)
        .put("free", estimate.free).put("sufficient", estimate.sufficient)
}

internal fun PocketSession.webModelAction(action: String, q: JSONObject): String? {
    if (!webModelControl) return MODEL_PERMISSION
    when (action) {
        "pauseAllModels" -> {
            components.pauseAll()
        }
        "selectModel" -> {
            val id = q.optString("offline")
            if (id !in offlineModelIds || offlineBenchmarkBlocked) return WEB_MODEL_UNAVAILABLE
            val asr = SpeechBackend.entries.find { it.component == id }
            if (!routes.local(asr != null)) return WEB_SELECT_LOCAL
            val value = q.optString("device")
            val device = when {
                asr?.qnn == true && value == "NPU" -> GgufDevice.CPU // NPU is a separate, dedicated graph.
                asr?.qnn == true -> return WEB_MODEL_UNAVAILABLE
                value == "CPU" -> GgufDevice.CPU
                value == "VULKAN" && offline.gpuSupported && asr?.gguf != false -> GgufDevice.VULKAN
                value == "HEXAGON" && offline.npuReady && asr?.gguf != false -> GgufDevice.HEXAGON
                else -> return WEB_MODEL_UNAVAILABLE
            }
            val accepted = if (asr != null) {
                backendReady(asr) && offline.selectSpeechBackend(asr, device)
            } else {
                val mt = TextModel.entries.first { it.component == id }
                offline.textReady(mt) && offline.selectTextModel(mt, device)
            }
            if (!accepted) return WEB_MODEL_UNAVAILABLE
        }
        "autoWarm", "warmModel" -> {
            val speech = q.opt("speech") as? Boolean ?: return WEB_MODEL_UNAVAILABLE
            if (!routes.local(speech)) return WEB_SELECT_LOCAL
            val model = if (speech) speechBackend.name else offline.textModel.component
            if (offlineBenchmarkBlocked || q.opt("model") != model || q.opt("previous") != offline.autoWarm(speech))
                return COMPONENT_CHANGED
            if (action == "autoWarm") {
                offline.setAutoWarm(speech, q.opt("enabled") as? Boolean ?: return WEB_MODEL_UNAVAILABLE)
            } else if (!offline.warmManually(speech)) return "当前无法预热，请检查手机和模型状态。"
        }
        "speechBackend" -> {
            if (!routes.local(true)) return WEB_SELECT_LOCAL
            if (q.optString("previous") != speechBackend.name) return "识别后端已变化，请重新确认。"
            val selected = SpeechBackend.entries.find { it.name == q.optString("backend") }
            if (selected == null || !backendReady(selected) || !selectSpeechBackend(selected))
                return "请先安装识别模型，并结束使用中的任务。"
        }
        else -> return WEB_MODEL_UNAVAILABLE
    }
    return null
}

// Some tracking downloads share dependencies with speech models. Authorize the exact
// component plan again at execution time, even if a quote was previously approved.
internal fun PocketSession.webTransfer(action: String, q: JSONObject, secure: Boolean): String? {
    val ids = webComponents(q)
    if (ids.isEmpty() || (action != "download" && q.has("captionPack"))) return COMPONENT_CHANGED
    if (needsModelGrant(ids)) return MODEL_PERMISSION
    if (action == "download" && needsPhoneFile(ids)) return ENGINE_FILE
    if (action == "download" && !q.matchesWebPlan(components.pendingPlan(ids))) return COMPONENT_CHANGED
    if (action == "remove" && ids.any { it in offlineModelIds }) {
        if (!secure) return WEB_SECURE
        return webServices.removal.request(ids.single(), q)
    }
    val id = ids.first()
    if (action == "remove" && npuRuntimeInUse(id)) return COMPONENT_CHANGED
    if (action == "remove" && ui.cameraOpen && id in components.catalog.plan(ui.cameraModel))
        return "相机正在使用这个组件。"
    val accepted = when (action) {
        "download" -> components.downloadAll(ids)
        "pause" -> components.pause(id)
        "cancel" -> components.cancel(id)
        "remove" -> components.remove(id)
        else -> return COMPONENT_CHANGED
    }
    if (!accepted) return COMPONENT_CHANGED
    return null
}

private fun PocketSession.offlineState(component: (String) -> JSONObject, secure: Boolean): JSONObject {
    val asrDevice = if (speechBackend.qnn) "NPU" else offline.speechDevice.name
    fun engine(speech: Boolean): JSONObject {
        val online = routes.forTask(speech)
        val label = if (routes.extension(speech) != null) "Extension" else if (routes.peer(speech) != null) "LAN" else if (online != null) online.provider.title + " · " + online.model(speech)
            else if (speech) offline.speechLabel else offline.textLabel
        return JSONObject().put("ready", if (speech) dictationReady else translationModelReady)
            .put("state", offline.warmState(speech).value.name).put("automatic", offline.autoWarm(speech))
            .put("canWarm", webModelControl && routes.local(speech) && offline.canWarm(speech))
            .put("label", label)
    }
    return JSONObject().put("allowed", webModelControl)
        .put("captionPack", JSONArray(captionPack()))
        .put("backend", speechBackend.name).put("recommended", offline.recommended.name)
        .put("gpuSupported", offline.gpuSupported).put("npuSupported", offline.npuSupported)
        .put("npuReady", offline.npuReady).put("npuDownloadId", offline.npuDownloadId)
        .put("checkingModel", offline.checkingModel).put("failedModel", offline.failedModel)
        .put("lowMemory", offline.lowMemory)
        .put("textModel", offline.textModel.component)
        .put("speechDevice", asrDevice).put("textDevice", offline.textDevice.name)
        .put("asrCloud", routes.cloud(true)).put("mtCloud", routes.cloud(false))
        .put("asrLan", routes.lan(true)).put("mtLan", routes.lan(false))
        .put("asrExtension", routes.extension(true) != null).put("mtExtension", routes.extension(false) != null)
        .put("blocked", offlineBenchmarkBlocked)
        .put("asr", engine(true)).put("mt", engine(false))
        .put("models", JSONArray(offlineModelIds.map { id ->
            val asr = SpeechBackend.entries.find { it.component == id }
            val mt = TextModel.entries.find { it.component == id }
            val selected = asr == speechBackend || mt == offline.textModel
            val device = when {
                asr?.qnn == true -> "NPU"
                !selected -> "CPU"
                asr != null -> asrDevice
                else -> offline.textDevice.name
            }
            val label = if (asr != null) {
                if (selected) offline.speechLabel else asr.title
            } else if (selected) offline.textLabel else "CPU · " + checkNotNull(mt).title
            component(id).also { if (webModelControl && secure) webServices.removal.describe(id, it) }
                .put("backend", asr?.name ?: "MT").put("engine", label)
                .put("gguf", asr?.gguf != false).put("selected", selected)
                .put("recommended", asr == offline.recommended || mt == offline.recommendedText)
                .put("device", device)
                .put("experimental", device == "VULKAN" || (asr?.qnn == true || device == "HEXAGON") && qnnDeviceSoc != "SM8750")
                .put("supported", if (asr == null) components.catalog[id].incompatibility.isEmpty() else backendSupported(asr))
        }))
}

internal fun PocketSession.writeModelState(result: JSONObject, language: String, full: Boolean, secure: Boolean) {
    fun notice(source: String) = statusText(source, language)
    fun component(id: String): JSONObject {
        val state = components[id]
        val spec = components.catalog[id]
        val result = JSONObject().put("id", id).put("title", spec.title).put("version", spec.version)
            .put("dependencies", components.dependencies(id)).put("requiredBy", state.requiredBy)
            .put("phase", state.phase.name).put("bytes", state.bytes).put("total", state.total)
            .put("disk", state.disk).put("ownBytes", state.ownBytes).put("speed", state.speed)
            .put("detail", notice(state.detail)).put("error", notice(state.error)).put("installed", state.installed)
            .put("canPause", state.canPause).put("removable", state.removable && !npuRuntimeInUse(id))
            .put("resumable", state.resumable)
        if (inferenceRuntime(id)) result.put("inferenceRuntime", true)
        if (id == GGUF_HTP_RUNTIME && offline.npuSelected) result.put("selected", true)
        if (state.canDownload && components.engineArchive?.url == null) {
            val imports = components.missingEngines(listOf(id))
            if (imports.isNotEmpty()) result.put("imports", JSONArray(imports))
        }
        return result
    }
    result.put("offline", offlineState(::component, secure))
        .put("downloads", JSONArray(PoseModels.values().map { component(it.componentId) } + listOf(component(FACE_MODEL), component(GLR_MODEL))))
        .put("runtimes", JSONArray(components.runtimes.map { component(it.id) }))
        .put("componentDisk", components.disk)
        .put("translationDisk", offlineModelIds.sumOf { components[it].disk })
    val progress = components.downloadProgress()
    result.put("downloading", progress?.percent ?: -1)
        .put("backgroundLimited", components.backgroundLimited && progress != null)
    if (full) {
        // Metadata only comes from the bundled catalog. Never expose the user's storage paths.
        val files = JSONObject()
        val sources = JSONObject()
        for (spec in components.catalog.components) {
            files.put(spec.id, JSONArray(spec.files.map { JSONArray().put(it.name).put(it.bytes) }))
            modelSource(spec.id)?.let { sources.put(spec.id, it) }
        }
        result.put("componentFiles", files).put("componentSources", sources)
        // Reveal only the expected release filename and length, never the chosen URI or source URL.
        components.engineArchive?.takeIf { it.url == null }?.let {
            result.put("engineArchive", JSONObject().put("name", it.name).put("bytes", it.bytes))
        }
    }
}
