package io.pocketfbt

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import io.pocketfbt.translation.MicGate
import io.pocketfbt.translation.TranslationOptions
import io.pocketfbt.translation.VoiceStreamPhase
import java.net.Inet4Address

private val languages = mapOf("zh" to "中文", "en" to "英语", "ja" to "日语", "ko" to "韩语")

@Composable
internal fun GameVoicePage(tools: PocketSession, wide: Boolean, network: NetworkAccess,
                           openTarget: () -> Unit, back: () -> Unit,
                           modes: @Composable RowScope.() -> Unit) {
    BackHandler(enabled = tools.ui.page == Page.TEXT, onBack = back)
    val prefs = LocalContext.current.getSharedPreferences(tools.name, Context.MODE_PRIVATE)
    var options by remember(prefs) {
        val selected = prefs.getString("translationTargets", null).orEmpty().split(',')
            .filter { it in languages }.distinct().ifEmpty { listOf("en") }
        mutableStateOf(TranslationOptions(selected, prefs.getBoolean("translationOriginal", false),
            prefs.getBoolean("translationLabels", false)))
    }
    fun update(next: TranslationOptions) {
        options = next
        prefs.edit {
            putString("translationTargets", next.targets.joinToString(","))
            putBoolean("translationOriginal", next.showOriginal)
            putBoolean("translationLabels", next.labels)
        }
    }
    var showModels by remember { mutableStateOf(false) }
    if (tools.ui.page == Page.TEXT && showModels) SpeechModelsDialog(tools) { showModels = false }
    val active = tools.voice
    val controls: @Composable () -> Unit = {
        GameVoiceSession(tools, options, network, openTarget) { showModels = true }
    }
    val settings: @Composable () -> Unit = { VoiceSettings(options, active == null, ::update) }
    val result: @Composable () -> Unit = {
        if (active != null) Panel {
            Text("头顶字幕", style = MaterialTheme.typography.titleMedium)
            val last = tools.lastVoiceCaption
            if (last.isNotEmpty()) {
                Note("最近发往 VRChat · 由游戏决定显示")
                SelectionContainer { Text(last, style = MaterialTheme.typography.bodyLarge) }
            } else Note("译文发出后，会在这里显示最近一次发送的内容。")
            when (active.stream.phase) {
                VoiceStreamPhase.REFINING -> Note("正在按上下文复译…")
                VoiceStreamPhase.PARTIAL -> Note("分段翻译中 · 停顿后会按上下文复译")
                else -> Unit
            }
        }
    }
    val gap = Arrangement.spacedBy(10.dp)
    val scroll = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 14.dp)
    Column(Modifier.fillMaxSize().padding(top = LocalToolHeaderInset.current), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { modes() }
        if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
            Column(Modifier.weight(1f).then(scroll), verticalArrangement = gap) { controls(); result() }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 14.dp)) { settings() }
        } else Column(Modifier.fillMaxSize().then(scroll), verticalArrangement = gap) {
            controls()
            result()
            settings()
        }
    }
}

@Composable
private fun VoiceSettings(options: TranslationOptions, enabled: Boolean, update: (TranslationOptions) -> Unit) {
    val targets = options.targets
    Panel {
        Text("翻译设置", style = MaterialTheme.typography.titleMedium)
        Note(if (enabled) "语音语言自动识别。选择头顶字幕要显示的语言。" else "停止翻译后可修改语种和排版。")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((code, label) in languages) {
                val active = code in targets
                CompactSwitch(label, active, enabled = enabled && (!active || targets.size > 1)) {
                    update(options.copy(targets = if (active) targets - code else targets + code))
                }
            }
        }
        if (targets.size > 1) {
            Note(languages.getValue(targets.first()) + "译文排在首位。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (code in targets.drop(1)) TextButton(enabled = enabled, onClick = {
                    update(options.copy(targets = listOf(code) + (targets - code)))
                }) { Text("置顶" + languages.getValue(code)) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CompactSwitch("显示原文", options.showOriginal, enabled) { update(options.copy(showOriginal = !options.showOriginal)) }
            CompactSwitch("语种标签", options.labels, enabled) { update(options.copy(labels = !options.labels)) }
        }
    }
}

@Composable
private fun GameVoiceSession(tools: PocketSession, options: TranslationOptions, network: NetworkAccess,
                             openTarget: () -> Unit, openModels: () -> Unit) {
    val active = tools.voice
    val context = LocalContext.current
    var confirm by remember { mutableStateOf<OscTarget?>(null) }
    var pending by remember { mutableStateOf<Pair<OscTarget, TranslationOptions>?>(null) }
    var error by remember { mutableStateOf("") }
    // A permission result may return after this page was closed or after the target changed.
    val visible = tools.ui.page == Page.TEXT
    val visit = remember(visible) { Any() }
    var visibleVisit by remember { mutableStateOf<Any?>(null) }
    DisposableEffect(visible, visit) {
        visibleVisit = if (visible) visit else null
        onDispose { visibleVisit = null }
    }
    fun start(target: OscTarget, choices: TranslationOptions) {
        if (visibleVisit !== visit || tools.ui.page != Page.TEXT) return
        network.request(notifications = true) {
            if (visibleVisit === visit && tools.ui.page == Page.TEXT) tools.startVoice(target, choices)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val request = pending
        pending = null
        if (allowed && request != null) start(request.first, request.second)
        else if (!allowed) error = "未授予录音权限。"
    }
    val target = tools.osc.target
    val busy = tools.chat.locked || tools.chat.live || tools.benchmarkRunning || tools.dictation?.busy == true
    confirm?.takeIf { visible }?.let { expected ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("开启 VRChat 头顶字幕？") },
            text = {
                BlurDialogBackground()
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("VRChat 设备  " + expected.label)
                    Text("开启后，PocketOSC 用手机麦克风收音。游戏开麦时，译文会自动发到 VRChat 聊天框，附近玩家可以看到。录音在手机上处理，不会上传。")
                    Note("请在可信的局域网使用。游戏开麦时处理语音。关麦后只补发关麦前的尾句。")
                }
            }, confirmButton = {
                Button(onClick = {
                    confirm = null
                    error = ""
                    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        start(expected, options)
                    } else {
                        pending = expected to options
                        permission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }, enabled = expected == target && !busy) { Text("开启头顶字幕") }
            }, dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
    }
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("VRChat 语音翻译", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (active == null) Text(if (tools.speechReady) "离线就绪" else "模型未就绪",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        if (active == null) {
            Note("在 VRChat 开启 OSC。游戏开麦时靠近手机说话，译文会显示在你角色头顶的聊天框。关麦后只补发关麦前的尾句。")
            val hasTarget = target.endpoint?.address is Inet4Address
            if (hasTarget) Note("VRChat 设备  " + target.label)
            else Note("请先选择运行 VRChat 的电脑或 Quest。")
            if (!tools.speechReady) Note("请安装语音识别和文字翻译模型。")
            if (busy) Note("请先结束发送、监控广播、实时显示或测速。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (hasTarget && tools.speechReady) {
                    Button(onClick = { confirm = target }, enabled = visible && !busy && pending == null) { Text("开启头顶字幕") }
                }
                OutlinedButton(onClick = openTarget, enabled = visible && !tools.targetLocked) { Text("选择目标设备") }
                OutlinedButton(onClick = openModels, enabled = visible) { Text("离线模型") }
            }
            val notice = error.ifEmpty { tools.voiceNotice }
            if (notice.isNotEmpty()) Note(notice, error = true)
        } else {
            Note("VRChat 设备  " + target.label)
            Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(when (active.state) {
                    MicGate.State.STOPPED -> "正在启动手机麦克风"
                    MicGate.State.WAITING_FOR_STATUS -> "等待 VRChat 麦克风状态"
                    MicGate.State.MUTED -> "游戏已关麦 · 不再接收新语音"
                    MicGate.State.OPEN -> "游戏已开麦 · 正在收音"
                })
            }
            val status = when (active.state) {
                MicGate.State.WAITING_FOR_STATUS -> if (tools.micProbe.receivedGameStatus)
                    "游戏麦克风状态暂不可用，已暂停字幕。" else tools.micProbe.info.ifEmpty { active.status }
                else -> active.status.ifEmpty { tools.voiceNotice }
            }
            if (status.isNotEmpty()) Note(status)
            Note("译文自动发送，无提示音。可在此处或通知里停止。")
            OutlinedButton(onClick = { tools.stopVoice() }) { Text("停止翻译") }
        }
    }
}
