package io.pocketfbt

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import io.pocketfbt.components.Phase
import io.pocketfbt.translation.ASR_COMPONENT
import io.pocketfbt.translation.CpuNative
import io.pocketfbt.translation.MT_COMPONENT
import io.pocketfbt.translation.MicGate
import io.pocketfbt.translation.PreviewSample
import io.pocketfbt.translation.TranslationOptions
import io.pocketfbt.translation.TranslationPage
import io.pocketfbt.translation.VoiceTest
import io.pocketfbt.translation.pageDurationMs
import java.net.Inet4Address
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val languages = mapOf("zh" to "中文", "en" to "英语", "ja" to "日语", "ko" to "韩语")

/** Only display choices persist. Sample playback has no destination, microphone or network access. */
@Composable
internal fun TranslationPreview(tools: PocketSession, wide: Boolean, network: NetworkAccess,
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
    val visible = tools.ui.page == Page.TEXT
    val focused = LocalWindowInfo.current.isWindowFocused
    DisposableEffect(tools, visible) {
        onDispose { if (visible) tools.cancelVoiceTest() }
    }
    LaunchedEffect(tools, focused) {
        if (!focused && tools.voiceTest?.busy == true) tools.cancelVoiceTest()
    }
    var showModels by remember { mutableStateOf(false) }
    var showSample by remember { mutableStateOf(false) }
    if (visible && showModels) SpeechModelsDialog(tools) { showModels = false }
    if (visible && showSample) SampleDialog(options) { showSample = false }
    val active = tools.voice != null
    val controls: @Composable () -> Unit = {
        if (active) GameVoiceSession(tools, options, network, openTarget)
        else LocalVoiceTest(tools, options, visible && focused, { showModels = true }, { showSample = true })
    }
    val settings: @Composable () -> Unit = {
        VoiceSettings(options, ::update)
        if (!active) GameVoiceSession(tools, options, network, openTarget)
    }
    val result: @Composable () -> Unit = {
        if (active) Panel {
            Text("联动译文", style = MaterialTheme.typography.titleMedium)
            val pages = tools.voice?.pages.orEmpty()
            if (pages.isEmpty()) Note("同步后在游戏里开麦说话，译文会出现在这里。")
            else ResultPages(pages)
        } else TestResult(tools.voiceTest, tools::cancelVoiceTest)
    }
    val gap = Arrangement.spacedBy(10.dp)
    val scroll = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 14.dp)
    Column(Modifier.fillMaxSize().padding(top = LocalToolHeaderInset.current), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { modes() }
        if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
            Column(Modifier.weight(1f).then(scroll), verticalArrangement = gap) {
                controls()
                settings()
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 14.dp)) { result() }
        } else Column(Modifier.fillMaxSize().then(scroll), verticalArrangement = gap) {
            controls()
            result()
            settings()
        }
    }
}

@Composable
private fun LocalVoiceTest(tools: PocketSession, options: TranslationOptions, visible: Boolean,
                           openModels: () -> Unit, openSample: () -> Unit) {
    val context = LocalContext.current
    var hint by remember { mutableStateOf("") }
    var requesting by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        requesting = false
        hint = if (allowed) "已授权录音，请重新按住说话。" else "未获录音权限。可在系统设置中允许 PocketOSC 使用麦克风。"
    }
    val test = tools.voiceTest
    val busy = test?.busy == true
    val ready = tools.speechReady
    val checking = listOf(ASR_COMPONENT, MT_COMPONENT).any {
        val component = tools.components[it]
        component.busy || component.phase == Phase.CHECKING
    }
    val runtimeAvailable = CpuNative.available
    fun begin(): Boolean {
        if (!visible || !ready || busy || requesting) return false
        hint = ""
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requesting = true
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        return tools.startVoiceTest(options).also {
            if (!it) hint = "暂时无法录音。请让此页面保持在前台，再试一次。"
        }
    }
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("本机试译", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(when {
                ready -> "离线就绪"
                !runtimeAvailable -> "离线引擎不可用"
                checking -> "正在准备模型"
                else -> "模型未就绪"
            }, color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelMedium)
        }
        Text("自动识别 → " + options.targets.joinToString("、") { languages.getValue(it) })
        Note("无需连接 Quest。按住说话，松开就翻译。录音只在本机处理，不保存也不发送。")
        HoldToSpeak(ready && !requesting && visible, test, ::begin, tools::finishVoiceTest, tools::cancelVoiceTest)
        when {
            hint.isNotEmpty() -> Note(hint)
            !runtimeAvailable -> Note("当前设备或应用版本无法加载离线语音引擎。", error = true)
            checking -> Note("待模型安装并校验完成后，即可长按试译。")
            !ready -> Note("请先打开「离线模型」，安装语音识别和文字翻译模型。")
            test?.stage == VoiceTest.Stage.STARTING -> Note("请保持按住，等待录音开始。")
            test?.stage == VoiceTest.Stage.RECORDING -> Note("正在收音，滑出按钮可取消。")
            else -> Note("每次最多 " + VoiceTest.MAX_SECONDS + " 秒，建议一次说一句。")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilledTonalButton(onClick = openModels, enabled = !busy) { Text("离线模型") }
            FilledTonalButton(onClick = openSample, enabled = !busy) { Text("查看固定样例") }
        }
    }
}

@Composable
private fun HoldToSpeak(enabled: Boolean, test: VoiceTest?, start: () -> Boolean,
                        finish: () -> Unit, cancel: () -> Unit) {
    // Updating the label or the result must not restart the active pointer handler.
    val begin by rememberUpdatedState(start)
    val release by rememberUpdatedState(finish)
    val abort by rememberUpdatedState(cancel)
    val busy = test?.busy == true
    val acceptsPress by rememberUpdatedState(enabled && !busy)
    val scope = rememberCoroutineScope()
    val holdTimeout = LocalViewConfiguration.current.longPressTimeoutMillis
    var heldKey by remember { mutableStateOf<Int?>(null) }
    var keyHold by remember { mutableStateOf<Job?>(null) }
    var keyRecording by remember { mutableStateOf(false) }
    var heldPointer by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    val stage = test?.stage
    val recording = stage == VoiceTest.Stage.RECORDING
    val pressing = !busy && (heldKey != null || heldPointer)
    val fill by animateColorAsState(when {
        recording -> colors.tertiaryContainer
        !enabled || busy -> colors.surfaceContainerHigh
        pressing || focused || hovered -> colors.primaryContainer
        else -> colors.primary
    }, label = "Voice button fill")
    val foreground by animateColorAsState(when {
        recording -> colors.onTertiaryContainer
        !enabled || busy -> colors.onSurfaceVariant
        pressing || focused || hovered -> colors.onPrimaryContainer
        else -> colors.onPrimary
    }, label = "Voice button text")
    fun clearKey(): Boolean {
        keyHold?.cancel()
        keyHold = null
        heldKey = null
        return keyRecording.also { keyRecording = false }
    }
    val outline = if (focused && enabled) Modifier.border(2.dp, colors.primary, shape) else Modifier
    Surface(Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag("holdToSpeak")
        .semantics(mergeDescendants = true) {
            role = Role.Button
            if (!enabled || busy) disabled()
        }
        .onFocusChanged {
            focused = it.isFocused
            if (!focused && heldKey != null && clearKey()) abort()
        }.onPreviewKeyEvent { event ->
            val key = event.nativeKeyEvent
            if (key.keyCode != AndroidKeyEvent.KEYCODE_ENTER && key.keyCode != AndroidKeyEvent.KEYCODE_NUMPAD_ENTER &&
                key.keyCode != AndroidKeyEvent.KEYCODE_DPAD_CENTER && key.keyCode != AndroidKeyEvent.KEYCODE_BUTTON_A &&
                key.keyCode != AndroidKeyEvent.KEYCODE_SPACE) return@onPreviewKeyEvent false
            when (key.action) {
                AndroidKeyEvent.ACTION_DOWN -> {
                    if (key.repeatCount == 0 && heldKey == null && !heldPointer && acceptsPress) {
                        heldKey = key.keyCode
                        keyHold = scope.launch {
                            delay(holdTimeout)
                            if (acceptsPress) keyRecording = begin()
                        }
                    }
                }
                AndroidKeyEvent.ACTION_UP -> if (heldKey == key.keyCode && clearKey()) {
                    if (key.isCanceled) abort() else release()
                }
            }
            true
        }.focusable(enabled = enabled, interactionSource = interaction).hoverable(interaction, enabled)
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (heldKey != null || !acceptsPress) return@awaitEachGesture
                heldPointer = true
                var started = false
                var released = false
                try {
                    val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    if (!acceptsPress || !begin()) return@awaitEachGesture
                    started = true
                    longPress.consume()
                    waitForUpOrCancellation()?.let {
                        it.consume()
                        released = true
                        release()
                    }
                } finally {
                    heldPointer = false
                    if (started && !released) abort()
                }
            }
        }.then(outline), shape = shape, color = fill, contentColor = foreground) {
        Box(Modifier.padding(12.dp), contentAlignment = Alignment.Center) {
            Text(when {
                stage == VoiceTest.Stage.STARTING -> "正在打开麦克风"
                recording -> "请说话，松开翻译"
                stage == VoiceTest.Stage.PROCESSING -> "正在试译"
                enabled && pressing -> "继续按住…"
                else -> "长按说话"
            }, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun VoiceSettings(options: TranslationOptions, update: (TranslationOptions) -> Unit) {
    val targets = options.targets
    Panel {
        Text("翻译设置", style = MaterialTheme.typography.titleMedium)
        Note("语音语言自动识别。选择要显示的译文语言。")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((code, label) in languages) {
                val active = code in targets
                CompactSwitch(label, active, enabled = !active || targets.size > 1) {
                    update(options.copy(targets = if (active) targets - code else targets + code))
                }
            }
        }
        if (targets.size > 1) {
            Note(languages.getValue(targets.first()) + "译文排在首位。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (code in targets.drop(1)) TextButton(onClick = {
                    update(options.copy(targets = listOf(code) + (targets - code)))
                }) { Text("置顶" + languages.getValue(code)) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CompactSwitch("显示原文", options.showOriginal) { update(options.copy(showOriginal = !options.showOriginal)) }
            CompactSwitch("语种标签", options.labels) { update(options.copy(labels = !options.labels)) }
        }
    }
}

@Composable
private fun TestResult(test: VoiceTest?, cancel: () -> Unit) {
    Panel {
        Text("试译结果", style = MaterialTheme.typography.titleMedium)
        Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (test?.stage) {
                    null -> Note("说完一句话后，这里会显示翻好的文字。")
                    VoiceTest.Stage.STARTING, VoiceTest.Stage.RECORDING -> Note("松开后开始识别和翻译。")
                    VoiceTest.Stage.PROCESSING -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Note("录音已结束，正在本机识别和翻译。首次加载模型可能较慢。")
                        TextButton(onClick = cancel) { Text("取消试译") }
                    }
                    VoiceTest.Stage.FAILED -> Note(test.notice, error = true)
                    VoiceTest.Stage.COMPLETE -> {
                        val pages = test.pages
                        if (pages.isNotEmpty()) ResultPages(pages)
                        if (test.notice.isNotEmpty()) Note(test.notice)
                        if (test.original.isNotEmpty()) {
                            var showOriginal by remember(test) { mutableStateOf(pages.isEmpty()) }
                            if (pages.isNotEmpty()) TextButton(onClick = { showOriginal = !showOriginal }) {
                                Text(if (showOriginal) "收起识别原文" else "查看识别原文")
                            }
                            if (showOriginal) {
                                Text("识别原文", style = MaterialTheme.typography.labelMedium)
                                SelectionContainer { Text(test.original) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GameVoiceSession(tools: PocketSession, options: TranslationOptions, network: NetworkAccess, openTarget: () -> Unit) {
    val active = tools.voice
    val context = LocalContext.current
    var confirm by remember { mutableStateOf<OscTarget?>(null) }
    var pending by remember { mutableStateOf<Pair<OscTarget, TranslationOptions>?>(null) }
    var error by remember { mutableStateOf("") }
    fun start(target: OscTarget, choices: TranslationOptions) {
        network.request(notifications = true) {
            if (tools.ui.page == Page.TEXT) tools.startVoice(target, choices)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val request = pending
        pending = null
        if (allowed && request != null) start(request.first, request.second)
        else if (!allowed) error = "未授予录音权限。"
    }
    val target = tools.osc.target
    confirm?.let { expected -> AlertDialog(onDismissRequest = { confirm = null }, title = { Text("启动 VRChat 开麦联动？") },
        text = {
            BlurDialogBackground()
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        Text("VRChat 开麦联动", style = MaterialTheme.typography.titleMedium)
        if (active == null) {
            Note("由游戏开麦信号决定何时处理本机麦克风的声音，译文只显示在本机。")
            val busy = tools.voiceTest?.busy == true
            if (target.endpoint?.address !is Inet4Address) {
                FilledTonalButton(onClick = openTarget, enabled = !busy) { Text("设置 VRChat 设备") }
            } else {
                Note("当前设备  " + target.label)
                if (!tools.speechReady) Note("请先在上方安装两个离线模型。")
                Button(onClick = { confirm = target }, enabled = tools.speechReady && !busy && pending == null) {
                    Text("启动开麦联动")
                }
            }
            val notice = error.ifEmpty { tools.voiceNotice }
            if (notice.isNotEmpty()) Note(notice, error = true)
        } else {
            Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(when (active.state) {
                    MicGate.State.STOPPED -> "正在启动手机麦克风"
                    MicGate.State.WAITING_FOR_MUTE -> "等待游戏关麦同步。未同步时丢弃新音频。"
                    MicGate.State.MUTED -> "游戏已关麦，本机丢弃新音频。"
                    MicGate.State.OPEN -> "游戏已开麦，允许本机处理新音频。"
                })
            }
            Note("可用通知停止联动。本次会话沿用启动时的语种和排版。")
            val status = active.status.ifEmpty { tools.voiceNotice }
            if (status.isNotEmpty()) Note(status)
            OutlinedButton(onClick = { tools.stopVoice() }) { Text("停止翻译") }
        }
    }
}

@Composable
private fun ResultPages(pages: List<TranslationPage>, sample: Boolean = false) {
    var index by remember(pages) { mutableIntStateOf(0) }
    var playing by remember(pages) { mutableStateOf(false) }
    if (sample) LaunchedEffect(pages, playing) {
        while (playing && index < pages.lastIndex) {
            delay(pageDurationMs(pages[index].text))
            index++
        }
        playing = false
    }
    val text = pages[index].text
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Crossfade(text, label = "Voice result page") { page ->
            SelectionContainer(Modifier.fillMaxWidth().padding(12.dp)) { Text(page) }
        }
    }
    Note("第 ${index + 1} / ${pages.size} 页 · ${text.length} / $CHAT_LIMIT UTF-16 单元 · ${chatLines(text)} / $LINE_LIMIT 行")
    if (pages.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = { index-- }, enabled = !playing && index > 0) { Text("上一页译文") }
        TextButton(onClick = { index++ }, enabled = !playing && index < pages.lastIndex) { Text("下一页译文") }
        if (sample) TextButton(onClick = {
            if (!playing) index = 0
            playing = !playing
        }) { Text(if (playing) "停止演示" else "自动翻页") }
    }
}

@Composable
private fun SampleDialog(options: TranslationOptions, close: () -> Unit) {
    var sample by rememberSaveable { mutableStateOf(PreviewSample.SHORT) }
    var pages by remember(sample, options) { mutableStateOf<List<TranslationPage>?>(null) }
    LaunchedEffect(sample, options) {
        pages = try {
            withContext(Dispatchers.Default) { sample.pages(options) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
    }
    AlertDialog(onDismissRequest = close, title = { Text("固定样例") }, text = {
        BlurDialogBackground()
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Note("用预置文字查看译文和分页效果。样例不录音、不联网。")
            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (item in PreviewSample.entries) {
                    CompactChoice(item.title, sample == item) { sample = item }
                }
            }
            val ready = pages
            if (ready.isNullOrEmpty()) Note(if (ready == null) "正在排版…" else "此样例没有可显示的译文。", error = ready != null)
            else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { ResultPages(ready, sample = true) }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("完成") } })
}
