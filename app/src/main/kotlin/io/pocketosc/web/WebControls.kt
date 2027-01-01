package io.pocketosc.web

import android.Manifest
import android.content.pm.PackageManager
import io.pocketosc.BuildConfig
import io.pocketosc.Page
import io.pocketosc.PocketSession
import io.pocketosc.PoseOverlay
import io.pocketosc.core.TrackerSelection
import io.pocketosc.R
import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.ChatText
import io.pocketosc.chat.broadcastPresets
import io.pocketosc.chat.Delivery
import io.pocketosc.chat.EDITOR_LIMIT
import io.pocketosc.chat.LINE_LIMIT
import io.pocketosc.chat.PhraseStore
import io.pocketosc.chat.fieldValue
import io.pocketosc.chat.fields
import io.pocketosc.chat.intervals
import io.pocketosc.chat.splitCycleRange
import io.pocketosc.chat.splitIntervals
import io.pocketosc.chat.textProblem
import io.pocketosc.i18n.statusText
import io.pocketosc.network.OscTarget
import io.pocketosc.pose.FACE_LABEL
import io.pocketosc.pose.FACE_MODEL
import io.pocketosc.pose.GLR_MODEL
import io.pocketosc.pose.FaceDevice
import io.pocketosc.pose.GLR_LABEL
import io.pocketosc.pose.PoseModels
import io.pocketosc.solve.FaceSolver
import io.pocketosc.solve.FaceCalibration
import io.pocketosc.core.FaceFrame
import io.pocketosc.pose.description
import io.pocketosc.pose.hardwareNotice
import io.pocketosc.solve.PoseSolver.Smoothing
import io.pocketosc.translation.GameMic
import io.pocketosc.translation.TranslationOptions
import io.pocketosc.translation.mtLanguages
import org.json.JSONArray
import org.json.JSONObject

private fun JSONObject.captionPreferences(): TranslationOptions {
    val array = getJSONArray("targets")
    require(array.length() in 1..mtLanguages.size)
    val targets = List(array.length()) { array.getString(it).also { code -> require(code in mtLanguages) } }
    return TranslationOptions(targets, getBoolean("original"), getBoolean("labels"))
}

/** Main-thread API. Phone and browser share settings, model files, output locks and validation. */
internal fun PocketSession.webRequest(q: JSONObject, secure: Boolean = false): JSONObject {
    val uiLanguage = when (val code = q.optString("uiLanguage")) {
        "en", "ja", "ko" -> code
        else -> "zh"
    }
    fun error(message: String) = JSONObject().put("error", statusText(message, uiLanguage))
    val action = q.getString("action")
    if (benchmarkRunning && (action == "camera" || action == "start" || action == "restart" ||
            action == "model" || action == "faceProfile" || action == "faceDevice" || action == "trackingMode" || action == "remove")) return error(WEB_MODEL_UNAVAILABLE)
    val index = q.optInt("index", -1)
    val owner = screen
    val target = osc.target
    fun changeMode(face: Boolean) {
        require(!ui.active)
        if (owner != null) owner.setFaceMode(face) else {
            ui.faceMode = face
            saveTracking()
        }
    }
    fun changeFaceProfile(enhanced: Boolean) {
        require(ui.faceMode && !ui.active && ui.neutral != FaceCalibration.State.SAMPLING)
        if (owner != null) owner.selectFaceModel(enhanced) else {
            ui.enhancedFace = enhanced
            saveTracking()
        }
    }
    fun sameMode() = (q.opt("faceMode") ?: false) == ui.faceMode &&
        (!ui.faceMode || (q.opt("enhancedFace") ?: false) == ui.enhancedFace)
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
        "findPaired", "connectPaired", "connect", "disconnect" -> {
            if (action != "disconnect" && !lanGranted) return error("请先在手机上允许局域网访问。")
            webQuest.request(action, q)?.let { return error(it) }
        }
        "configureSplit" -> {
            if (q.getLong("revision") != chat.revision) return error("手机上的发送设置已变化，请重试。")
            val seconds = q.getInt("seconds")
            val cycles = q.getInt("cycles")
            if (seconds !in splitIntervals || cycles !in splitCycleRange) return error("不支持的分页间隔或轮数。")
            if (!chat.configureSplit(seconds, cycles)) return error("请先在手机上完成当前输入。")
        }
        "configureTranslation" -> {
            webServices.manualError(q, secure, upload = false)?.let { return error(it) }
            if (q.getLong("revision") != chat.revision) return error("手动翻译设置已变化，请重新确认。")
            if (chat.locked || chat.live || chat.composing || dictationBusy)
                return error("请先完成输入并停止发送和实时显示。")
            val language = q.getString("language")
            if (language !in mtLanguages) return error("不支持的目标语种。")
            chat.configureTranslation(language, q.getBoolean("showOriginal"))
        }
        "followGameMic" -> {
            // Changes only the next session. The phone still confirms the exact mic policy
            // and provider choices before any recording or online request can begin.
            if (voice != null) return error("请先停止翻译再修改字幕设置。")
            if (q.opt("previous") != followGameMic) return error("字幕设置已变化，请确认后重试。")
            followGameMic(q.opt("enabled") as? Boolean ?: return error("操作或参数无效，请检查设置。"))
        }
        "captionPreferences" -> {
            if (webServices.selection(true, secure) == null || webServices.selection(false, secure) == null)
                return error(WEB_SERVICE_UNAVAILABLE)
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
        "selectService", "modelSharing", "heartControl", "extensionControl", "benchmarkControl" ->
            webServices.request(action, q, secure)?.let { return error(it) }
        "pauseAllModels", "selectModel", "autoWarm", "warmModel", "speechBackend" ->
            webModelAction(action, q)?.let { return error(it) }
        "manualOptions" -> {
            if (q.getLong("revision") != chat.revision || !sameTarget()) return error("文字或目标已变化，请重新确认。")
            val live = q.getBoolean("live")
            val translate = q.getBoolean("translate")
            val split = q.getBoolean("split")
            // Stopping a phone-initiated live session must remain available on the web.
            // This is the only translated option that cannot start or refresh an upload.
            val stopOnly = chat.live && !live && chat.translate && split == chat.split
            if (translate && !stopOnly) webServices.manualError(q, secure, upload = live)?.let { return error(it) }
            if (chat.locked || chat.input.telemetry) return error("请先结束发送并切回手动输入。")
            if (chat.composing) return error("请先在手机上完成输入法组字。")
            if (dictationBusy) return error("请先结束手机上的语音输入。")
            if (translate && !chat.translationReady) return error("翻译尚未就绪，请检查翻译服务和模型。")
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
            if (dictationBusy) return error("请先结束手机上的语音输入。")
            if (action == "repeat" && !chat.automaticChatAvailable) return error("请先在手机上停止 VRChat 头顶字幕。")
            if (chat.locked && (!chat.interruptible || action != "edit" && action != "post"))
                return error("正在发送，请先停止广播。")
            if (chat.composing) return error("请先在手机上完成输入法组字。")
            if (q.getLong("revision") != chat.revision) return error("文字已在手机上修改，请重新载入后确认。")
            val realtime = action == "edit" && q.optBoolean("realtime")
            if (chat.translate && (realtime || action == "post" && !q.getBoolean("telemetry")))
                webServices.manualError(q, secure, upload = true)?.let { return error(it) }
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
            if (action != "edit" && !chat.sendWeb(Delivery.valueOf(action.uppercase())))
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
        "download", "pause", "cancel", "remove" -> webTransfer(action, q, secure)?.let { return error(it) }
        "model" -> {
            require(!ui.active)
            if (index == PoseModels.values().size || index == PoseModels.values().size + 1) {
                val enhanced = index != PoseModels.values().size
                if (!models.faceReady(enhanced, ui.faceDevices)) return error("请先下载该模型。")
                changeMode(true)
                changeFaceProfile(enhanced)
            } else {
                requireNotNull(model)
                if (!models.ready(model)) return error("请先下载该模型。")
                changeMode(false)
                if (owner != null) owner.selectModel(model) else { ui.model = model; saveTracking() }
            }
        }
        "trackingMode" -> {
            require(q.opt("previous") == ui.faceMode)
            changeMode(requireNotNull(q.opt("faceMode") as? Boolean))
        }
        "faceProfile" -> {
            require(q.opt("previous") == ui.enhancedFace)
            changeFaceProfile(requireNotNull(q.opt("enhancedFace") as? Boolean))
        }
        "faceDevice" -> {
            require(ui.faceMode && sameMode())
            val id = requireNotNull(q.opt("model") as? String)
            val current = when (id) {
                FACE_MODEL -> ui.faceDevices.holistic
                GLR_MODEL -> { require(ui.enhancedFace); ui.faceDevices.glr }
                else -> throw IllegalArgumentException("Unknown face model")
            }
            require(q.opt("previous") == current.name)
            val device = requireNotNull(FaceDevice.entries.find { it.name == q.opt("device") })
            if (!selectFaceDevice(id, device)) return error(WEB_MODEL_UNAVAILABLE)
        }
        "faceNeutral" -> {
            require(owner != null && ui.faceMode && ui.cameraOpen && !ui.active)
            require(q.opt("previous") == ui.neutral.name)
            require(ui.neutral == FaceCalibration.State.READY || ui.neutral == FaceCalibration.State.SAMPLING ||
                ui.ready && ui.faceFrame.detected(FaceFrame.FACE))
            owner.adjustNeutral()
        }
        "faceOptions" -> {
            require(ui.faceMode && !ui.active)
            val previous = q.getJSONObject("previous")
            require(previous.opt("nativeFace") == ui.nativeFace &&
                previous.opt("hands") == ui.faceHands && previous.opt("upper") == ui.faceUpper &&
                previous.opt("expressions") == ui.expressions)
            val nativeFace = requireNotNull(q.opt("nativeFace") as? Boolean)
            val hands = requireNotNull(q.opt("hands") as? Boolean)
            val upper = requireNotNull(q.opt("upper") as? Boolean)
            val expressions = requireNotNull(q.opt("expressions") as? Boolean)
            if (owner != null) owner.faceOptions(nativeFace, expressions, hands, upper) else {
                ui.nativeFace = nativeFace
                ui.expressions = expressions
                ui.faceHands = hands
                ui.faceUpper = upper
                saveTracking()
            }
        }
        "camera" -> {
            if (owner == null) return error("请将 PocketOSC 切到前台再开相机。")
            if (!owner.trackingCameraAvailable()) return error("这台设备不能拍摄全身。请在手机上开启身体追踪。")
            require(sameMode())
            if (!owner.trackingModelReady()) return error("请先选择并下载一个模型。")
            if (owner.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                return error("首次使用请在手机上点击打开相机并授权。")
            ui.page = Page.TRACKING
            owner.requestPreview()
        }
        "closeCamera" -> owner?.closeCamera()
        "height" -> {
            require(!ui.faceMode && !ui.active)
            ui.height = q.getInt("height").also { require(it in 50..300) }.toString()
            saveTracking()
        }
        "start", "restart" -> {
            require(owner != null && ui.ready && ui.active == (action == "restart"))
            if (!sameTarget()) return error("OSC 目标已变化，请重新确认。")
            require(sameMode())
            if (ui.faceMode) {
                require(ui.neutral != FaceCalibration.State.SAMPLING && q.opt("neutral") == ui.neutral.name)
                require(action == "start" && q.opt("nativeFace") == ui.nativeFace &&
                    q.opt("hands") == ui.faceHands && q.opt("upper") == ui.faceUpper &&
                    q.opt("expressions") == ui.expressions)
            } else {
                require(!q.has("selectedMask") || q.opt("selectedMask") == ui.selection.mask())
                val cm = if (action == "restart") ui.height.toInt() else q.getInt("height")
                target.tracking(cm, ui.selection)
                ui.height = cm.toString()
            }
            if (ui.active) owner.endTracking()
            owner.startTracking()
        }
        "stop" -> owner?.endTracking()
        "points" -> {
            require(!ui.active && !ui.faceMode)
            require(!q.has("previousCustom") || q.opt("previousCustom") == ui.customMask)
            require(!q.has("previousPoints") || q.opt("previousPoints") == ui.points)
            val count = requireNotNull(q.get("points") as? Int)
            if (count == 0) {
                val mask = requireNotNull(q.get("mask") as? Int)
                require(mask in 1..TrackerSelection.ALL)
                if (owner != null) owner.setCustomPoints(mask) else {
                    ui.customMask = mask
                    ui.points = 0
                    saveTracking()
                }
            } else {
                require(count in listOf(1, 3, 5, 6))
                if (owner != null) owner.setPoints(count) else { ui.points = count; saveTracking() }
            }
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
    return webState(q.optBoolean("full"), knownHistory, uiLanguage, secure, q.optString("detail"))
}

// Deliberately omit capture data, ASR results and draft translations. Only the phone
// can start its own microphone. The browser sees only published captions here.
private fun PocketSession.captionState(language: String): JSONObject {
    val active = voice
    return JSONObject().put("active", active != null)
        .put("followGameMic", followGameMic)
        .put("inputSilenced", active?.inputSilenced == true)
        .put("gameMic", (active?.gameMic ?: GameMic.OFF).name)
        .put("onlineNotice", statusText(active?.onlineNotice.orEmpty(), language))
        .put("capturing", active?.captureReady == true).put("ticket", voiceTicket.toString())
        .put("caption", if (active != null) lastVoiceCaption else "")
        .put("preferences", JSONObject().put("targets", JSONArray(captionOptions.targets))
            .put("original", captionOptions.showOriginal).put("labels", captionOptions.labels))
}

private fun PocketSession.webState(full: Boolean, knownHistory: String, language: String, secure: Boolean, detail: String): JSONObject {
    fun notice(source: String) = statusText(source, language)
    val result = if (ui.cameraOpen) screen?.skeletonState() ?: JSONObject() else JSONObject()
        .put("mask", 0).put("width", 0).put("heightPx", 0).put("front", false).put("joints", JSONArray())
    val sample = monitor.reading
    val rate = heart.bpm
    result.put("https", remote.secureAddress()).put("browserAddress", peer)
        .put("microphone", webMicrophone.state(secure)).put("services", webServices.state(secure, language, detail))
    result.put("address", osc.target.host).put("port", osc.target.port)
        .put("targetLocked", targetLocked).put("targetLockHint", if (targetLocked) notice(targetLockHint) else "")
        .put("oscAutomatic", osc.automatic).put("oscSearching", discovery.searching)
        .put("oscSearchFailed", discovery.failed).put("lanGranted", lanGranted)
        .put("oscDevices", JSONArray(discovery.devices.map {
            JSONObject().put("name", it.name).put("address", it.target.host).put("port", it.target.port)
        }))
    webQuest.writeState(result, language)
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
        .put("heartConnected", heart.running).put("heartBpm", rate ?: JSONObject.NULL)
        .put("values", JSONObject(fields.keys.associateWith { fieldValue(it, sample, rate) }))
        .put("template", input.template).put("sound", input.sound).put("seconds", input.seconds)
        .put("preview", chat.preview).put("problem", notice(chat.problem)).put("publishing", chat.publishing)
        .put("sending", chat.sending).put("output", notice(chat.output))
    // Camera polls can run five times per second. Keep the browser's existing log when
    // the last ID still matches. Use decimal strings to avoid JavaScript integer rounding.
    if (full || knownHistory != chat.history.lastOrNull()?.id?.toString()) {
        result.put("history", JSONArray(chat.history.map { JSONObject().put("id", it.id.toString()).put("text", it.text) }))
    }
    result.put("phrases", JSONArray(phrases.items)).put("phoneDictation", dictation?.busy == true)
        .put("voice", captionState(language))
    result.put("cameraOpen", ui.cameraOpen).put("foreground", screen != null)
        .put("cameraSupported", screen?.trackingCameraAvailable() ?: true)
        .put("cameraAllowed", screen?.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
        .put("approximate", ui.approximate)
        .put("ready", ui.ready).put("active", ui.active)
        .put("stats", notice(screen?.trackingStats(language) ?: ui.stats))
        .put("status", notice(screen?.trackingStatus(language) ?: ui.status))
        .put("points", ui.points).put("selectedMask", ui.selection.mask()).put("customMask", ui.customMask)
        .put("progress", ui.progress).put("height", ui.height)
        .put("enhancedFace", ui.enhancedFace).put("faceBackend", ui.faceBackend)
        .put("holisticDevice", ui.faceDevices.holistic.name).put("glrDevice", ui.faceDevices.glr.name)
        .put("glrNpu", models.glrNpu).put("glrNpuReady", models.glrNpuReady)
        .put("benchmarkRunning", benchmarkRunning)
        .put("faceMode", ui.faceMode).put("nativeFace", ui.nativeFace).put("expressions", ui.expressions)
        .put("hands", ui.faceHands).put("upper", ui.faceUpper)
        .put("faceVisible", ui.faceFrame.visible()).put("avatarFace", ui.avatarFace ?: JSONObject.NULL)
        .put("neutral", ui.neutral.name).put("neutralProgress", ui.neutralProgress)
        .put("faceMeters", JSONArray(listOf(ui.faceFrame.value(FaceSolver.BLINK), ui.faceFrame.value("v2/JawOpen"),
            maxOf(ui.faceFrame.value("v2/MouthSmileLeft"), ui.faceFrame.value("v2/MouthSmileRight")),
            ui.faceFrame.value("PocketOSC/Hand/Left/Grip"), ui.faceFrame.value("PocketOSC/Hand/Right/Grip"),
            ui.faceFrame.value("PocketOSC/Upper/Left/Raise"), ui.faceFrame.value("PocketOSC/Upper/Right/Raise"),
            ui.faceFrame.value("v2/TongueOut"))))
        .put("model", if (ui.faceMode) PoseModels.values().size + (if (ui.enhancedFace) 1 else 0) else ui.model.ordinal).put("lens", ui.lensIndex).put("smoothing", ui.profile.ordinal)
        .put("lenses", JSONArray(ui.lenses.map(::notice)).put(notice("恢复自动选镜")))
    writeModelState(result, language, full, secure)
    if (full) {
        val resources = webResources(language)
        val bones = JSONArray()
        for (edge in PoseOverlay.bones()) bones.put(JSONArray().put(edge[0].ordinal).put(edge[1].ordinal)
            .put(edge[0].name.startsWith("RIGHT_")))
        val faceDescriptions = listOf(resources.getString(R.string.face_model_summary),
            resources.getString(R.string.face_glr_summary))
        result.put("bones", bones).put("uiLanguage", language)
            .put("poseDescriptions", JSONArray(PoseModels.values().map { notice(it.description) } + faceDescriptions))
            .put("poseNotices", JSONArray(PoseModels.values().map { notice(it.hardwareNotice) } + listOf("", "")))
            .put("profiles", JSONArray(resources.getStringArray(R.array.profiles).toList()))
            .put("names", JSONArray(resources.getStringArray(R.array.tracker_names).toList()))
            .put("models", JSONArray(PoseModels.values().map { it.label } + listOf(FACE_LABEL, GLR_LABEL)))
            .put("modelNotes", JSONArray(PoseModels.values().map {
                listOf(it.description, it.hardwareNotice).filter(String::isNotEmpty)
                    .joinToString(if (language == "zh") "。" else " ", transform = ::notice)
            } + faceDescriptions))
            .put("sizes", JSONArray(PoseModels.values().map { models[it].total } + listOf(models.face.total, models.glr.total)))
            .put("languages", JSONArray(mtLanguages.map { JSONArray().put(it.key).put(notice(it.value)) }))
            .put("tokens", JSONArray(fields.map { JSONArray().put(it.key).put(notice(it.value)) }))
            .put("chatLimit", CHAT_LIMIT).put("editorLimit", EDITOR_LIMIT).put("lineLimit", LINE_LIMIT)
            .put("templateLimit", EDITOR_LIMIT)
            .put("phraseLimit", PhraseStore.LIMIT).put("version", BuildConfig.VERSION_NAME)
            .put("splitIntervals", JSONArray(splitIntervals)).put("splitCycleRange", JSONArray(splitCycleRange.toList()))
            .put("intervals", JSONArray(intervals))
            .put("presets", JSONArray(broadcastPresets.map {
                JSONArray().put(it.id).put(notice(it.label)).put(it.template)
            }))
    }
    return result
}
