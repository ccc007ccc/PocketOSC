package io.pocketfbt

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import io.pocketfbt.translation.MicGate
import io.pocketfbt.translation.PreviewSample
import io.pocketfbt.translation.TranslationOptions
import io.pocketfbt.translation.TranslationPage
import io.pocketfbt.translation.pageDurationMs
import java.net.Inet4Address
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val languages = mapOf("en" to "英语", "ja" to "日语", "ko" to "韩语")

/** Only display choices persist. Sample playback has no destination, microphone or network access. */
@Composable
internal fun TranslationPreview(tools: PocketSession, wide: Boolean, network: NetworkAccess,
                                openTarget: () -> Unit, check: () -> Unit, back: () -> Unit,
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
    var sample by rememberSaveable { mutableStateOf(PreviewSample.SHORT) }
    val settings: @Composable () -> Unit = {
        Panel {
            Text("离线翻译 · 固定样例", style = MaterialTheme.typography.titleMedium)
            Note("固定样例模拟开关麦和收音。演示不录音、不联网，也不发送 OSC。")
            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (item in PreviewSample.entries) {
                    CompactChoice(item.title, sample == item) { sample = item }
                }
            }
            Text("中文 → " + options.targets.joinToString("、") { languages.getValue(it) })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val selected = options.targets
                for ((language, label) in languages) {
                    val active = language in selected
                    CompactSwitch(label, active, enabled = !active || selected.size > 1) {
                        update(options.copy(targets = if (active) selected - language else selected + language))
                    }
                }
            }
            if (options.targets.size > 1) {
                Note("第一项是主译文。点下方语言将它移到最前。")
                FlowRow {
                    for (code in options.targets.drop(1)) {
                        TextButton({ update(options.copy(targets = listOf(code) + (options.targets - code))) }) {
                            Text("置顶" + languages.getValue(code))
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CompactSwitch("显示原文", options.showOriginal) { update(options.copy(showOriginal = !options.showOriginal)) }
                CompactSwitch("语种标签", options.labels) { update(options.copy(labels = !options.labels)) }
            }
        }
    }
    val preview: @Composable () -> Unit = {
        key(sample, options) { SamplePages(sample, options, tools.ui.page == Page.TEXT) }
    }
    Column(Modifier.fillMaxSize().padding(top = LocalToolHeaderInset.current), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            modes()
            CompactAction("检查开麦", enabled = tools.voice == null, onClick = check)
        }
        val gap = Arrangement.spacedBy(10.dp)
        val scroll = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 14.dp)
        if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
            Column(Modifier.weight(1f).then(scroll), verticalArrangement = gap) {
                if (tools.voice != null) VoicePreview(tools, options, network, openTarget)
                settings()
                if (tools.voice == null) VoicePreview(tools, options, network, openTarget)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 14.dp)) { preview() }
        } else Column(Modifier.fillMaxSize().then(scroll), verticalArrangement = gap) {
            if (tools.voice != null) VoicePreview(tools, options, network, openTarget)
            preview()
            settings()
            if (tools.voice == null) VoicePreview(tools, options, network, openTarget)
        }
    }
}

@Composable
private fun VoicePreview(tools: PocketSession, options: TranslationOptions, network: NetworkAccess, openTarget: () -> Unit) {
    val active = tools.voice
    val context = LocalContext.current
    var showModels by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<OscTarget?>(null) }
    var pending by remember { mutableStateOf<Pair<OscTarget, TranslationOptions>?>(null) }
    var error by remember { mutableStateOf("") }
    fun start(target: OscTarget, choices: TranslationOptions) {
        network.request(notifications = true) { tools.startVoice(target, choices) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val request = pending
        pending = null
        if (allowed && request != null) start(request.first, request.second)
        else if (!allowed) error = "未授予录音权限。"
    }
    if (showModels) SpeechModelsDialog(tools) { showModels = false }
    val target = tools.osc.target
    confirm?.let { expected -> AlertDialog(onDismissRequest = { confirm = null }, title = { Text("开始本机语音预览？") },
        text = {
            BlurDialogBackground()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("开麦信号来源  " + expected.label)
                Text("会话期间手机麦克风保持开启，锁屏后也继续。只有游戏开麦时才处理声音。手机只在本机显示结果，不上传录音或发送聊天消息。")
                Note("当前使用限时开麦。未收到关麦时，最多在本机处理 12 秒，超时会丢弃待处理内容。启动后请先在游戏中关麦。")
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
            }, enabled = expected == target) { Text("开启麦克风") }
        }, dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } }) }
    Panel {
        Text("手机麦克风 · 本机预览", style = MaterialTheme.typography.titleMedium)
        if (active == null) {
            Note("先安装离线模型并选定 VRChat 设备。仅在手机上显示语音翻译结果。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CompactAction("离线模型") { showModels = true }
                if (target.endpoint?.address !is Inet4Address) CompactAction("设置 VRChat 设备", onClick = openTarget)
                else Button(onClick = { confirm = target }, enabled = tools.speechReady && pending == null) { Text("开始本机预览") }
            }
            val notice = error.ifEmpty { tools.voiceNotice }
            if (notice.isNotEmpty()) Note(notice, error = true)
        } else {
            Text(when (active.state) {
                MicGate.State.STOPPED -> "正在启动手机麦克风"
                MicGate.State.WAITING_FOR_MUTE -> "手机麦克风已开启 · 等待游戏关麦同步"
                MicGate.State.MUTED -> "游戏已关麦 · 丢弃新音频"
                MicGate.State.OPEN -> "游戏已开麦 · 已允许本机处理新音频"
            })
            Note("本次会话使用启动时选择的语种和排版。")
            val status = active.status.ifEmpty { tools.voiceNotice }
            if (status.isNotEmpty()) Note(status)
            OutlinedButton(onClick = { tools.stopVoice() }) { Text("停止翻译") }
            val pages = active.pages
            var index by remember(pages) { mutableIntStateOf(0) }
            if (pages.isNotEmpty()) {
                Text(pages[index].text)
                Note("第 " + (index + 1) + "/" + pages.size + " 页")
                if (pages.size > 1) FlowRow {
                    TextButton(onClick = { index-- }, enabled = index > 0) { Text("上一页译文") }
                    TextButton(onClick = { index++ }, enabled = index < pages.lastIndex) { Text("下一页译文") }
                }
            }
        }
    }
}

@Composable
private fun SamplePages(sample: PreviewSample, options: TranslationOptions, visible: Boolean) {
    var pages by remember { mutableStateOf<List<TranslationPage>?>(null) }
    var index by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        pages = try {
            withContext(Dispatchers.Default) { sample.pages(options) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
    }
    Panel {
        Text("聊天框预览", style = MaterialTheme.typography.titleMedium)
        val ready = pages
        if (ready.isNullOrEmpty()) {
            Note(if (ready == null) "正在排版…" else "无法排版此样例。", error = ready != null)
            return@Panel
        }
        val text = ready[index].text
        Text(text)
        Note("${text.length} / $CHAT_LIMIT 单元 · ${chatLines(text)} / $LINE_LIMIT 行 · 第 ${index + 1}/${ready.size} 页")
        if (ready.size > 1) {
            LaunchedEffect(playing, visible) {
                if (!visible) playing = false
                while (playing && index < ready.lastIndex) {
                    delay(pageDurationMs(ready[index].text))
                    index++
                }
                playing = false
            }
            FlowRow {
                TextButton({ index-- }, enabled = !playing && index > 0) { Text("上一页") }
                TextButton({ index++ }, enabled = !playing && index < ready.lastIndex) { Text("下一页") }
                TextButton({
                    if (!playing) index = 0
                    playing = !playing
                }) { Text(if (playing) "停止演示" else "自动翻页") }
            }
        }
    }
}
