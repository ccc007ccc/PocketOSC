package io.pocketosc.web

import android.Manifest
import android.content.pm.PackageManager
import io.pocketosc.BuildConfig
import io.pocketosc.Page
import io.pocketosc.PocketSession
import io.pocketosc.PoseOverlay
import io.pocketosc.R
import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.ChatText
import io.pocketosc.chat.DEFAULT_TEMPLATE
import io.pocketosc.chat.Delivery
import io.pocketosc.chat.EDITOR_LIMIT
import io.pocketosc.chat.LINE_LIMIT
import io.pocketosc.chat.PhraseStore
import io.pocketosc.chat.SHORT_TEMPLATE
import io.pocketosc.chat.fieldValue
import io.pocketosc.chat.fields
import io.pocketosc.chat.intervals
import io.pocketosc.chat.splitCycleRange
import io.pocketosc.chat.splitIntervals
import io.pocketosc.chat.textProblem
import io.pocketosc.components.GGUF_HTP_RUNTIME
import io.pocketosc.components.Kind
import io.pocketosc.components.acceptsProgress
import io.pocketosc.components.modelSource
import io.pocketosc.i18n.statusText
import io.pocketosc.network.OscTarget
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.componentId
import io.pocketosc.pose.description
import io.pocketosc.pose.hardwareNotice
import io.pocketosc.network.localEndpoint
import io.pocketosc.solve.PoseSolver.Smoothing
import io.pocketosc.online.model
import io.pocketosc.translation.GgufDevice
import io.pocketosc.translation.TextModel
import io.pocketosc.translation.qnnDeviceSoc
import io.pocketosc.translation.SpeechBackend
import io.pocketosc.translation.TranslationOptions
import io.pocketosc.translation.mtLanguages
import org.json.JSONArray
import org.json.JSONObject

private val offlineModelIds = SpeechBackend.entries.map { it.component } + TextModel.entries.map { it.component }
private const val PHONE_ONLY = "在线服务只能在手机上使用。"
private const val UNAVAILABLE = "模型或运行设备不可用，请检查下载与使用状态。"
private const val COMPONENT_CHANGED = "组件正在使用或状态已变化，请刷新后重试。"
private const val MODEL_PERMISSION = "请在手机的网页控制中允许管理离线模型。"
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
        .put("runtimes", JSONArray(missingRuntimes.filterNot { it in ids }))
        .put("qnnLicense", components.needsQnnLicense(missingRuntimes))
        .put("download", estimate.cost.download).put("required", estimate.required)
        .put("free", estimate.free).put("sufficient", estimate.sufficient)
}

private fun JSONObject.captionPreferences(): TranslationOptions {
    val array = getJSONArray("targets")
    require(array.length() in 1..mtLanguages.size)
    val targets = List(array.length()) { array.getString(it).also { code -> require(code in mtLanguages) } }
    return TranslationOptions(targets, getBoolean("original"), getBoolean("labels"))
}

/** Main-thread API. Phone and browser share settings, model files, output locks and validation. */
internal fun PocketSession.webRequest(q: JSONObject): JSONObject {
    val uiLanguage = when (val code = q.optString("uiLanguage")) {
        "en", "ja", "ko" -> code
        else -> "zh"
    }
    fun error(message: String) = JSONObject().put("error", statusText(message, uiLanguage))
    val action = q.getString("action")
    if (benchmarkRunning && (action == "camera" || action == "start" || action == "restart" ||
            action == "model" || action == "remove")) return error(UNAVAILABLE)
    val index = q.optInt("index", -1)
    val owner = screen
    val target = osc.target
    val model = PoseModels.values().getOrNull(index)
    fun sameTarget() = q.has("address") && q.has("port") &&
        q.getString("address") == target.host && q.getInt("port") == target.port
    fun targetUnchanged() = !q.has("previousAddress") || q.getString("previousAddress") == target.host &&
        q.getInt("previousPort") == target.port && q.optBoolean("previousAutomatic", osc.automatic) == osc.automatic
    val liveTicket = q.optString("liveTicket").takeIf { it.length == 32 && it.all { c -> c in 'a'..'f' || c in '0'..'9' } }
    chat.expireWebLive()
    when (action) {
        "state" -> chat.keepWebLive(liveTicket)
        "stopWebLive" -> {
            if (liveTicket != null) chat.stopWebLive(liveTicket, q.optLong("liveEpoch", -1))
            return JSONObject().put("stopped", true)
        }
        "closeWeb" -> {
            remote.close()
            return JSONObject().put("closed", true)
        }
        "target" -> {
            if (!targetUnchanged()) return error("手机上的 OSC 目标已变化，请重新设置。")
            if (!setTarget(OscTarget(q.getString("address").trim(), q.getInt("port"))))
                return error(targetLockHint)
        }
        "automaticTarget" -> {
            if (!targetUnchanged()) return error("手机上的 OSC 目标已变化，请重新设置。")
            if (!lanGranted) return error("请先在手机上允许局域网访问。")
            if (!useAutomaticTarget()) return error(targetLockHint)
        }
        "discoveredTarget" -> {
            if (!targetUnchanged()) return error("手机上的 OSC 目标已变化，请重新设置。")
            val device = discovery.devices.find { it.name == q.getString("name") &&
                it.target.host == q.getString("address") && it.target.port == q.getInt("port") }
                ?: return error("此设备已离线或地址已变化，请重新选择。")
            if (!selectTarget(device)) return error(targetLockHint)
        }
        "connect" -> {
            if (monitor.setup.active) return error("请先在手机上完成设备选择或配对。")
            require(!monitor.running)
            val host = q.getString("host").trim()
            val port = q.getInt("adbPort").toString()
            localEndpoint(host, port)
            monitor.connect(host, port)
        }
        "disconnect" -> {
            if (monitor.setup.active) return error("请先在手机上完成设备选择或配对。")
            monitor.stop()
        }
        "configureSplit" -> {
            if (q.getLong("revision") != chat.revision) return error("手机上的发送设置已变化，请重试。")
            val seconds = q.getInt("seconds")
            val cycles = q.getInt("cycles")
            if (seconds !in splitIntervals || cycles !in splitCycleRange) return error("不支持的分页间隔或轮数。")
            if (!chat.configureSplit(seconds, cycles)) return error("请先在手机上完成当前输入。")
        }
        "configureTranslation" -> {
            if (routes.translation != null) return error(PHONE_ONLY)
            if (q.getLong("revision") != chat.revision) return error("手动翻译设置已变化，请重新确认。")
            if (chat.locked || chat.live || chat.composing || dictation?.busy == true)
                return error("请先完成输入并停止发送和实时显示。")
            val language = q.getString("language")
            if (language !in mtLanguages) return error("不支持的目标语种。")
            chat.configureTranslation(language, q.getBoolean("showOriginal"))
        }
        "captionPreferences" -> {
            if (routes.online) return error(PHONE_ONLY)
            if (q.getJSONObject("previous").captionPreferences() != captionOptions)
                return error("字幕设置已变化，请确认后重试。")
            if (!setCaptionOptions(q.getJSONObject("preferences").captionPreferences()))
                return error("请先停止翻译再修改字幕设置。")
        }
        "stopCaptions" -> {
            if (voice == null || q.optString("ticket") != voiceTicket.toString())
                return error("字幕会话已变化，请刷新后重试。")
            stopVoice()
        }
        "pauseAllModels" -> {
            if (!webModelControl) return error(MODEL_PERMISSION)
            components.pauseAll()
        }
        "selectModel" -> {
            if (!webModelControl) return error(MODEL_PERMISSION)
            val id = q.optString("offline")
            if (id !in offlineModelIds || offlineBenchmarkBlocked) return error(UNAVAILABLE)
            val asr = SpeechBackend.entries.find { it.component == id }
            if (routes.forTask(asr != null) != null) return error(PHONE_ONLY)
            val value = q.optString("device")
            val device = when {
                asr?.qnn == true && value == "NPU" -> GgufDevice.CPU // NPU is a separate, dedicated graph.
                asr?.qnn == true -> return error(UNAVAILABLE)
                value == "CPU" -> GgufDevice.CPU
                value == "VULKAN" && offline.gpuSupported && asr?.gguf != false -> GgufDevice.VULKAN
                value == "HEXAGON" && offline.npuReady && asr?.gguf != false -> GgufDevice.HEXAGON
                else -> return error(UNAVAILABLE)
            }
            val accepted = if (asr != null) {
                backendReady(asr) && offline.selectSpeechBackend(asr, device)
            } else {
                val mt = TextModel.entries.first { it.component == id }
                offline.textReady(mt) && offline.selectTextModel(mt, device)
            }
            if (!accepted) return error(UNAVAILABLE)
        }
        "speechBackend", "warmModel" -> {
            if (!webModelControl) return error(MODEL_PERMISSION)
            if (routes.forTask(action == "speechBackend" || q.optBoolean("speech")) != null) return error(PHONE_ONLY)
            if (q.optString("previous") != speechBackend.name) return error("识别后端已变化，请重新确认。")
            if (action == "speechBackend") {
                val selected = SpeechBackend.entries.find { it.name == q.optString("backend") }
                if (selected == null || !backendReady(selected) || !selectSpeechBackend(selected))
                    return error("请先安装识别模型，并结束使用中的任务。")
            } else {
                val speech = q.getBoolean("speech")
                if (autoWarm(speech) || !canWarm(speech)) return error("当前无法预热，请检查手机和模型状态。")
                warmManually(speech)
            }
        }
        "manualOptions" -> {
            if (q.getLong("revision") != chat.revision || !sameTarget()) return error("文字或目标已变化，请重新确认。")
            val live = q.getBoolean("live")
            val translate = q.getBoolean("translate")
            val split = q.getBoolean("split")
            // Stopping a phone-initiated live session must remain available on the web.
            // This is the only translated option that cannot start or refresh an upload.
            val stopOnly = chat.live && !live && chat.translate && split == chat.split
            if (translate && routes.translation != null && !stopOnly) return error(PHONE_ONLY)
            if (chat.locked || chat.input.telemetry) return error("请先结束发送并切回手动输入。")
            if (chat.composing) return error("请先在手机上完成输入法组字。")
            if (dictation?.busy == true) return error("请先结束手机上的语音输入。")
            if (translate && !chat.translationReady) return error("请先在手机上安装离线翻译模型。")
            if (live) {
                if (!chat.automaticChatAvailable) return error("请先在手机上停止 VRChat 头顶字幕。")
                if (!lanGranted || target.endpoint == null) return error("请先设置 OSC 目标并允许局域网访问。")
                if (liveTicket == null || !chat.mayStartWebLive(liveTicket, q.optLong("liveEpoch", -1)))
                    return error("实时显示会话已变化，请重新确认。")
                if ((!chat.live || chat.translate && !translate) && !q.optBoolean("confirmed"))
                    return error("请先确认实时公开发送。")
            } else chat.setLive(false)
            chat.enableTranslation(translate)
            chat.enableSplit(split)
            if (live) chat.startWebLive(checkNotNull(liveTicket))
            if (chat.live != live) return error("请先在手机上完成当前输入。")
        }
        "edit", "draft", "post", "repeat" -> {
            if (dictation?.busy == true) return error("请先结束手机上的语音输入。")
            if (action == "repeat" && !chat.automaticChatAvailable) return error("请先在手机上停止 VRChat 头顶字幕。")
            if (chat.locked && (!chat.interruptible || action != "edit" && action != "post"))
                return error("正在发送，请先停止广播。")
            if (chat.composing) return error("请先在手机上完成输入法组字。")
            if (q.getLong("revision") != chat.revision) return error("文字已在手机上修改，请重新载入后确认。")
            val realtime = action == "edit" && q.optBoolean("realtime")
            // Editing a non-live draft does not trigger inference. A remote action
            // must never be able to upload text or consume the phone's API credit.
            if (routes.translation != null && chat.translate &&
                (realtime || action == "post" && !q.getBoolean("telemetry"))) return error(PHONE_ONLY)
            if (realtime && !chat.ownsWebLive(liveTicket)) return error("网页实时显示已停止。")
            if ((action != "edit" || realtime) && !sameTarget())
                return error("OSC 目标已变化，请重新确认。")
            val updated = ChatText(telemetry = q.getBoolean("telemetry"), sound = q.getBoolean("sound"),
                seconds = q.getInt("seconds"), plain = q.getString("plain"), template = q.getString("template"))
            if (chat.locked && (updated.telemetry || chat.input.copy(plain = updated.plain) != updated))
                return error("正在发送，请先停止广播。")
            if (action != "edit") {
                if (target.endpoint == null) return error("请先设置 OSC 目标。")
                if (!updated.telemetry && action != "post" &&
                    (chat.live || chat.translate || textProblem(updated.plain).isNotEmpty()))
                    return error("草稿和广播需要单页原文，请先关闭实时显示和翻译。")
                chat.problemFor(updated).takeIf { it.isNotEmpty() }?.let { return error(it) }
            }
            chat.edit(updated, realtime)
            // Never send a previous draft if a concurrent editor or an active page group refused this edit.
            if (chat.input != updated) return error("文字已在手机上修改，请重新载入后确认。")
            if (realtime) chat.keepWebLive(liveTicket)
            if (action != "edit" && !chat.send(Delivery.valueOf(action.uppercase())))
                return error(chat.problem.ifEmpty { "请先设置 OSC 目标。" })
        }
        "cancelPages" -> {
            if (!chat.interruptible || q.optString("ticket") != chat.pageTicket)
                return error("手机上的发送设置已变化，请重试。")
            chat.cancelPages()
        }
        "mute" -> chat.stop()
        "preferences" -> {
            if (chat.locked) return error("正在发送，请先停止广播。")
            if (q.getLong("revision") != chat.revision) return error("手机上的发送设置已变化，请重试。")
            val seconds = q.getInt("seconds")
            if (seconds !in intervals) return error("不支持的广播间隔。")
            chat.edit(chat.input.copy(seconds = seconds, sound = q.getBoolean("sound")))
        }
        "phrase" -> {
            val phrase = q.getString("phrase")
            if (phrase !in phrases.items) return error("这条常用语已修改或删除。")
            if (!sameTarget()) return error("OSC 目标已变化，请重新确认。")
            if (!chat.sendPhrase(phrase)) return error("请设置 OSC 目标并停止当前发送。")
        }
        "savePhrase" -> {
            val original = if (q.isNull("original")) null else q.getString("original")
            val value = q.getString("phrase")
            if (!phrases.save(original, value)) return error(phrases.problem(original, value)
                .ifEmpty { "这条常用语已修改或删除。" })
        }
        "removePhrase" -> {
            val phrase = q.getString("phrase")
            if (phrase !in phrases.items) return error("这条常用语已修改或删除。")
            phrases.remove(phrase)
        }
        "download", "pause", "cancel", "remove" -> {
            val ids = webComponents(q)
            if (ids.isEmpty() || (action != "download" && q.has("captionPack"))) return error(COMPONENT_CHANGED)
            if (needsModelGrant(ids)) return error(MODEL_PERMISSION)
            if (action == "download" && needsPhoneFile(ids)) return error(ENGINE_FILE)
            if (action == "download" && !q.matchesWebPlan(components.pendingPlan(ids))) return error(COMPONENT_CHANGED)
            if (action == "remove" && ids.any { it in offlineModelIds }) return error("请在手机上移除语音和翻译模型。")
            val id = ids.first()
            if (action == "remove" && npuRuntimeInUse(id)) return error(COMPONENT_CHANGED)
            if (action == "remove" && ui.cameraOpen && id in components.catalog.plan(ui.model.componentId))
                return error("相机正在使用这个组件。")
            val accepted = when (action) {
                "download" -> components.downloadAll(ids)
                "pause" -> components.pause(id)
                "cancel" -> components.cancel(id)
                else -> components.remove(id)
            }
            if (!accepted) return error(COMPONENT_CHANGED)
        }
        "model" -> {
            requireNotNull(model)
            if (!models.ready(model)) return error("请先下载该模型。")
            if (owner != null) owner.selectModel(model) else { ui.model = model; saveTracking() }
        }
        "camera" -> {
            if (owner == null) return error("请将 PocketOSC 切到前台再开相机。")
            if (!owner.trackingCameraAvailable()) return error("这台设备不能拍摄全身。请在手机上开启身体追踪。")
            if (!models.ready(ui.model)) return error("请先选择并下载一个模型。")
            if (owner.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                return error("首次使用请在手机上点击打开相机并授权。")
            ui.page = Page.TRACKING
            owner.requestPreview()
        }
        "closeCamera" -> owner?.closeCamera()
        "height" -> {
            require(!ui.active)
            ui.height = q.getInt("height").also { require(it in 50..300) }.toString()
            saveTracking()
        }
        "start", "restart" -> {
            require(owner != null && ui.ready && ui.active == (action == "restart"))
            if (!sameTarget()) return error("OSC 目标已变化，请重新确认。")
            val cm = if (action == "restart") ui.height.toInt() else q.getInt("height")
            target.tracking(cm, ui.points)
            ui.height = cm.toString()
            if (ui.active) owner.endTracking()
            owner.startTracking()
        }
        "stop" -> owner?.endTracking()
        "points" -> {
            val count = q.getInt("points")
            require(!ui.active && count in listOf(3, 5, 6))
            if (owner != null) owner.setPoints(count) else { ui.points = count; saveTracking() }
        }
        "lens" -> {
            require(owner != null && ui.cameraOpen && ui.lenses.isNotEmpty() && index in 0..ui.lenses.size)
            owner.selectLens(index)
        }
        "smoothing" -> {
            val mode = requireNotNull(Smoothing.values().getOrNull(index))
            if (owner != null) owner.smooth(mode) else { ui.profile = mode; saveTracking() }
        }
        else -> return error("不支持的操作。")
    }
    val knownHistory = if (action == "state") q.optString("knownHistory") else ""
    return webState(q.optBoolean("full"), knownHistory, uiLanguage)
}

// Deliberately omit capture data, ASR results and draft translations. Only the phone
// can start recording. The browser can stop the session and see its published text.
private fun PocketSession.captionState(): JSONObject {
    val active = voice
    return JSONObject().put("active", active != null)
        .put("followGameMic", followGameMic)
        .put("capturing", active?.captureReady == true).put("ticket", voiceTicket.toString())
        .put("caption", if (active != null) lastVoiceCaption else "")
        .put("preferences", JSONObject().put("targets", JSONArray(captionOptions.targets))
            .put("original", captionOptions.showOriginal).put("labels", captionOptions.labels))
}

private fun PocketSession.offlineState(component: (String) -> JSONObject): JSONObject {
    val asrDevice = if (speechBackend.qnn) "NPU" else offline.speechDevice.name
    fun engine(speech: Boolean): JSONObject {
        val online = routes.forTask(speech)
        val label = if (online != null) online.provider.title + " · " + online.model(speech)
            else if (speech) offline.speechLabel else offline.textLabel
        return JSONObject().put("ready", if (speech) dictationReady else translationModelReady)
            .put("state", warmState(speech).value.name).put("automatic", autoWarm(speech))
            .put("canWarm", webModelControl && !autoWarm(speech) && canWarm(speech))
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
        .put("asrCloud", routes.speech != null).put("mtCloud", routes.translation != null)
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
            component(id).put("backend", asr?.name ?: "MT").put("engine", label)
                .put("gguf", asr?.gguf != false).put("selected", selected)
                .put("recommended", asr == offline.recommended || mt == offline.recommendedText)
                .put("device", device)
                .put("experimental", device == "VULKAN" || (asr?.qnn == true || device == "HEXAGON") && qnnDeviceSoc != "SM8750")
                .put("supported", if (asr == null) components.catalog[id].incompatibility.isEmpty() else backendSupported(asr))
        }))
}

private fun PocketSession.webState(full: Boolean, knownHistory: String, language: String): JSONObject {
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
    val result = if (ui.cameraOpen) screen?.skeletonState() ?: JSONObject() else JSONObject()
        .put("mask", 0).put("width", 0).put("heightPx", 0).put("front", false).put("joints", JSONArray())
    val sample = monitor.reading
    val hardware = sample?.hardware
    result.put("address", osc.target.host).put("port", osc.target.port)
        .put("targetLocked", targetLocked).put("targetLockHint", if (targetLocked) notice(targetLockHint) else "")
        .put("oscAutomatic", osc.automatic).put("oscSearching", discovery.searching)
        .put("oscSearchFailed", discovery.failed).put("lanGranted", lanGranted)
        .put("oscDevices", JSONArray(discovery.devices.map {
            JSONObject().put("name", it.name).put("address", it.target.host).put("port", it.target.port)
        }))
        .put("host", monitor.host).put("adbPort", monitor.port).put("running", monitor.running)
        .put("connected", monitor.fresh).put("retry", monitor.retry).put("connectionError", notice(monitor.error))
        .put("device", hardware?.model ?: "Meta Quest").put("chips", hardware?.chips.orEmpty())
        .put("cores", hardware?.cores ?: JSONObject.NULL).put("android", hardware?.android.orEmpty())
        .put("cpu", sample?.cpu ?: JSONObject.NULL).put("gpu", sample?.gpu ?: JSONObject.NULL)
        .put("ram", sample?.ram ?: JSONObject.NULL).put("memory", sample?.memory.orEmpty())
    val input = chat.input
    result.put("revision", chat.revision).put("telemetry", input.telemetry).put("plain", input.plain)
        .put("draftRevision", chat.draftRevision).put("phoneComposing", chat.composing)
        .put("live", chat.live).put("liveWeb", chat.liveWeb).put("translate", chat.translate)
        .put("liveEpoch", chat.webLiveEpoch)
        .put("split", chat.split).put("translationReady", chat.translationReady)
        .put("splitSeconds", chat.splitSeconds).put("splitCycles", chat.splitCycles)
        .put("interruptible", chat.interruptible).put("pageTicket", chat.pageTicket)
        .put("pageRestoreRevision", chat.pageRestoreRevision)
        .put("translationLanguage", chat.translationLanguage).put("translationLabel", notice(chat.translationLabel))
        .put("showOriginal", chat.showOriginal).put("livePreview", chat.livePreview).put("busyManual", chat.busyManual)
        .put("values", JSONObject(fields.keys.associateWith { fieldValue(it, sample) }))
        .put("template", input.template).put("sound", input.sound).put("seconds", input.seconds)
        .put("preview", chat.preview).put("problem", notice(chat.problem)).put("publishing", chat.publishing)
        .put("sending", chat.sending).put("output", notice(chat.output))
    // Camera polls can run five times per second. Keep the browser's existing log when
    // the last ID still matches. Use decimal strings to avoid JavaScript integer rounding.
    if (full || knownHistory != chat.history.lastOrNull()?.id?.toString()) {
        result.put("history", JSONArray(chat.history.map { JSONObject().put("id", it.id.toString()).put("text", it.text) }))
    }
    result.put("phrases", JSONArray(phrases.items)).put("phoneDictation", dictation?.busy == true)
        .put("voice", captionState()).put("offline", offlineState(::component))
    result.put("cameraOpen", ui.cameraOpen).put("foreground", screen != null)
        .put("cameraSupported", screen?.trackingCameraAvailable() ?: true)
        .put("cameraAllowed", screen?.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
        .put("approximate", ui.approximate)
        .put("ready", ui.ready).put("active", ui.active)
        .put("stats", notice(screen?.trackingStats(language) ?: ui.stats))
        .put("status", notice(screen?.trackingStatus(language) ?: ui.status))
        .put("points", ui.points).put("progress", ui.progress).put("height", ui.height)
        .put("model", ui.model.ordinal).put("lens", ui.lensIndex).put("smoothing", ui.profile.ordinal)
        .put("lenses", JSONArray(ui.lenses.map(::notice)).put(notice("恢复自动选镜")))
        .put("downloads", JSONArray(PoseModels.values().map { component(it.componentId) }))
        .put("runtimes", JSONArray(components.runtimes.map { component(it.id) }))
        .put("componentDisk", components.disk)
        .put("translationDisk", offlineModelIds.sumOf { components[it].disk })
    val progress = components.downloadProgress()
    result.put("downloading", progress?.percent ?: -1)
        .put("backgroundLimited", components.backgroundLimited && progress != null)
    if (full) {
        val resources = webResources(language)
        val bones = JSONArray()
        for (edge in PoseOverlay.bones()) bones.put(JSONArray().put(edge[0].ordinal).put(edge[1].ordinal)
            .put(edge[0].name.startsWith("RIGHT_")))
        // Metadata only comes from the bundled catalog. Never expose the user's storage paths.
        val files = JSONObject()
        val sources = JSONObject()
        for (spec in components.catalog.components) {
            files.put(spec.id, JSONArray(spec.files.map { JSONArray().put(it.name).put(it.bytes) }))
            modelSource(spec.id)?.let { sources.put(spec.id, it) }
        }
        result.put("bones", bones).put("uiLanguage", language)
            .put("componentFiles", files).put("componentSources", sources)
            .put("poseDescriptions", JSONArray(PoseModels.values().map { notice(it.description) }))
            .put("poseNotices", JSONArray(PoseModels.values().map { notice(it.hardwareNotice) }))
            .put("profiles", JSONArray(resources.getStringArray(R.array.profiles).toList()))
            .put("names", JSONArray(resources.getStringArray(R.array.tracker_names).toList()))
            .put("models", JSONArray(PoseModels.values().map { it.label }))
            .put("modelNotes", JSONArray(PoseModels.values().map {
                listOf(it.description, it.hardwareNotice).filter(String::isNotEmpty)
                    .joinToString(if (language == "zh") "。" else " ", transform = ::notice)
            }))
            .put("sizes", JSONArray(PoseModels.values().map { models[it].total }))
            .put("languages", JSONArray(mtLanguages.map { JSONArray().put(it.key).put(notice(it.value)) }))
            .put("tokens", JSONArray(fields.map { JSONArray().put(it.key).put(notice(it.value)) }))
            .put("chatLimit", CHAT_LIMIT).put("editorLimit", EDITOR_LIMIT).put("lineLimit", LINE_LIMIT)
            .put("templateLimit", EDITOR_LIMIT)
            .put("phraseLimit", PhraseStore.LIMIT).put("version", BuildConfig.VERSION_NAME)
            .put("splitIntervals", JSONArray(splitIntervals)).put("splitCycleRange", JSONArray(splitCycleRange.toList()))
            .put("intervals", JSONArray(intervals)).put("standard", DEFAULT_TEMPLATE).put("shortText", SHORT_TEMPLATE)
        // Reveal only the expected release filename and length, never the chosen URI or source URL.
        components.engineArchive?.takeIf { it.url == null }?.let {
            result.put("engineArchive", JSONObject().put("name", it.name).put("bytes", it.bytes))
        }
    }
    return result
}
