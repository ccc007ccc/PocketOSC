package io.pocketfbt

import android.Manifest
import android.content.pm.PackageManager
import io.pocketfbt.pose.PoseModels
import io.pocketfbt.translation.MT_COMPONENT
import io.pocketfbt.translation.ASR_COMPONENT
import io.pocketfbt.pose.componentId
import io.pocketfbt.pose.description
import io.pocketfbt.pose.hardwareNotice
import io.pocketfbt.solve.PoseSolver.Smoothing
import org.json.JSONArray
import org.json.JSONObject

/** Main-thread API. Phone and browser share settings, model files, output locks and validation. */
internal fun PocketSession.webRequest(q: JSONObject): JSONObject {
    fun error(message: String) = JSONObject().put("error", message)
    val action = q.getString("action")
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
            require(!monitor.running)
            val host = q.getString("host").trim()
            val port = q.getInt("adbPort").toString()
            localEndpoint(host, port)
            monitor.host = host
            monitor.port = port
            monitor.start()
        }
        "disconnect" -> monitor.stop()
        "manualOptions" -> {
            if (q.getLong("revision") != chat.revision || !sameTarget()) return error("文字或目标已变化，请重新确认。")
            val live = q.getBoolean("live")
            val translate = q.getBoolean("translate")
            val split = q.getBoolean("split")
            if (chat.locked || chat.input.telemetry) return error("请先结束发送并切回手动输入。")
            if (chat.composing) return error("请先在手机上完成输入法组字。")
            if (translate && !chat.translationReady) return error("请先在手机上安装离线翻译模型。")
            if (live) {
                if (!chat.automaticChatAvailable) return error("请先在手机上停止 VRChat 头顶字幕。")
                if (dictation?.busy == true) return error("请先结束手机上的语音输入。")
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
            if (action != "edit" && dictation?.busy == true) return error("请先结束手机上的语音输入。")
            if (action == "repeat" && !chat.automaticChatAvailable) return error("请先在手机上停止 VRChat 头顶字幕。")
            if (chat.locked) return error("正在发送，请先停止广播。")
            if (chat.composing) return error("请先在手机上完成输入法组字。")
            if (q.getLong("revision") != chat.revision) return error("文字已在手机上修改，请重新载入后确认。")
            val realtime = action == "edit" && q.optBoolean("realtime")
            if (realtime && !chat.ownsWebLive(liveTicket)) return error("网页实时显示已停止。")
            if ((action != "edit" || realtime) && !sameTarget())
                return error("OSC 目标已变化，请重新确认。")
            val updated = ChatText(telemetry = q.getBoolean("telemetry"), sound = q.getBoolean("sound"),
                seconds = q.getInt("seconds"), plain = q.getString("plain"), template = q.getString("template"))
            if (action != "edit") {
                if (target.endpoint == null) return error("请先设置 OSC 目标。")
                if (!updated.telemetry && action != "post" &&
                    (chat.live || chat.translate || textProblem(updated.plain).isNotEmpty()))
                    return error("草稿和广播需要单页原文，请先关闭实时显示和翻译。")
                chat.problemFor(updated).takeIf { it.isNotEmpty() }?.let { return error(it) }
            }
            chat.edit(updated, realtime)
            if (realtime) chat.keepWebLive(liveTicket)
            if (action != "edit" && !chat.send(Delivery.valueOf(action.uppercase())))
                return error(chat.problem.ifEmpty { "请先设置 OSC 目标。" })
        }
        "mute" -> { cancelDictation(); chat.stop() }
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
            val id = if (q.has("runtime")) {
                components.runtimes.find { it.id == q.getString("runtime") }?.id ?: return error("未知的运行库。")
            } else model?.componentId ?: return error("未知的模型。")
            if (action == "remove" && ui.cameraOpen && id in components.catalog.plan(ui.model.componentId))
                return error("相机正在使用这个组件。")
            val accepted = when (action) {
                "download" -> components.download(id)
                "pause" -> components.pause(id)
                "cancel" -> components.cancel(id)
                else -> components.remove(id)
            }
            if (!accepted) return error("组件正在使用或状态已变化，请刷新后重试。")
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
            if (!sameTarget()) return error("OSC 目标已变更，请重新确认。")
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
    return webState(q.optBoolean("full"))
}

private fun PocketSession.webState(full: Boolean): JSONObject {
    fun component(id: String): JSONObject {
        val state = components[id]
        val spec = components.catalog[id]
        return JSONObject().put("id", id).put("title", spec.title).put("version", spec.version)
            .put("dependencies", components.dependencies(id)).put("requiredBy", state.requiredBy)
            .put("phase", state.phase.name).put("bytes", state.bytes).put("total", state.total)
            .put("disk", state.disk).put("ownBytes", state.ownBytes).put("speed", state.speed)
            .put("detail", state.detail).put("error", state.error).put("installed", state.installed)
            .put("canPause", state.canPause).put("removable", state.removable).put("resumable", state.resumable)
    }
    val result = if (ui.cameraOpen) screen?.skeletonState() ?: JSONObject() else JSONObject()
        .put("mask", 0).put("width", 0).put("heightPx", 0).put("front", false).put("joints", JSONArray())
    val sample = monitor.reading
    val hardware = sample?.hardware
    result.put("address", osc.target.host).put("port", osc.target.port)
        .put("targetLocked", targetLocked).put("targetLockHint", if (targetLocked) targetLockHint else "")
        .put("oscAutomatic", osc.automatic).put("oscSearching", discovery.searching)
        .put("oscSearchFailed", discovery.failed).put("lanGranted", lanGranted)
        .put("oscDevices", JSONArray(discovery.devices.map {
            JSONObject().put("name", it.name).put("address", it.target.host).put("port", it.target.port)
        }))
        .put("host", monitor.host).put("adbPort", monitor.port).put("running", monitor.running)
        .put("connected", monitor.fresh).put("retry", monitor.retry).put("connectionError", monitor.error)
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
        .put("translationLanguage", chat.translationLanguage).put("translationLabel", chat.translationLabel)
        .put("showOriginal", chat.showOriginal).put("livePreview", chat.livePreview).put("busyManual", chat.busyManual)
        .put("values", JSONObject(fields.keys.associateWith { fieldValue(it, sample) }))
        .put("template", input.template).put("sound", input.sound).put("seconds", input.seconds)
        .put("preview", chat.preview).put("problem", chat.problem).put("publishing", chat.publishing)
        .put("sending", chat.sending).put("output", chat.output)
    result.put("history", JSONArray(chat.history.map { JSONObject().put("id", it.id).put("text", it.text) }))
        .put("phrases", JSONArray(phrases.items))
    result.put("cameraOpen", ui.cameraOpen).put("foreground", screen != null)
        .put("cameraSupported", screen?.trackingCameraAvailable() ?: true)
        .put("cameraAllowed", screen?.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
        .put("approximate", ui.approximate)
        .put("ready", ui.ready).put("active", ui.active).put("stats", ui.stats).put("status", ui.status)
        .put("points", ui.points).put("progress", ui.progress).put("height", ui.height)
        .put("model", ui.model.ordinal).put("lens", ui.lensIndex).put("smoothing", ui.profile.ordinal)
        .put("lenses", JSONArray(ui.lenses).put("恢复自动选镜"))
        .put("downloads", JSONArray(PoseModels.values().map { component(it.componentId) }))
        .put("runtimes", JSONArray(components.runtimes.map { component(it.id) }))
        .put("componentDisk", components.disk)
        .put("translationDisk", components[MT_COMPONENT].disk + components[ASR_COMPONENT].disk)
        .put("backgroundLimited", components.backgroundLimited && components.downloadProgress() != null)
    if (full) {
        val bones = JSONArray()
        for (edge in PoseOverlay.BONES) bones.put(JSONArray().put(edge[0].ordinal).put(edge[1].ordinal)
            .put(edge[0].name.startsWith("RIGHT_")))
        result.put("bones", bones).put("profiles", JSONArray(profiles)).put("names", JSONArray(trackers))
            .put("models", JSONArray(PoseModels.values().map { it.label }))
            .put("modelNotes", JSONArray(PoseModels.values().map {
                listOf(it.description, it.hardwareNotice).filter(String::isNotEmpty).joinToString("。")
            }))
            .put("sizes", JSONArray(PoseModels.values().map { models[it].total }))
            .put("tokens", JSONArray(fields.map { JSONArray().put(it.key).put(it.value) }))
            .put("chatLimit", CHAT_LIMIT).put("editorLimit", EDITOR_LIMIT).put("lineLimit", LINE_LIMIT)
            .put("templateLimit", EDITOR_LIMIT)
            .put("phraseLimit", PhraseStore.LIMIT).put("version", BuildConfig.VERSION_NAME)
            .put("intervals", JSONArray(intervals)).put("standard", DEFAULT_TEMPLATE).put("shortText", SHORT_TEMPLATE)
    }
    return result
}
