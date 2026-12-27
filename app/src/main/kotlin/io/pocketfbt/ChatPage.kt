package io.pocketfbt

import android.content.ClipData
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.toClipEntry
import kotlinx.coroutines.launch
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pocketfbt.translation.VoiceDictation

@Composable
internal fun ChatPage(tools: PocketSession, wide: Boolean, openTarget: () -> Unit, network: NetworkAccess) {
    var translation by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val switch: (Boolean) -> Unit = { focus.clearFocus(); translation = it }
    val chat = tools.chat
    val mode = if (translation) 2 else if (chat.input.telemetry) 1 else 0
    val modeControl = remember(chat) {
        movableContentOf { modifier: Modifier, selected: Int, onSwitch: (Boolean) -> Unit ->
            ModeSwitch(chat, modifier, selected, onSwitch)
        }
    }
    ChatModeContent(mode) {
        if (translation) {
            GameVoicePage(tools, wide, network, openTarget, { switch(false) }) {
                modeControl(Modifier.weight(1f), mode, switch)
            }
        } else {
            val request = deliveryAction(tools, network)
            if (!chat.input.telemetry) {
                ManualChat(tools, openTarget, network, request) { modeControl(Modifier.weight(1f), mode, switch) }
            } else {
                val editor: @Composable () -> Unit = {
                    Panel { TelemetryEditor(chat) { modeControl(Modifier.weight(1f), mode, switch) } }
                }
                val preview: @Composable () -> Unit = { PreviewPanel(tools, openTarget, request, compact = false) }
                val inset = LocalToolHeaderInset.current
                val scroll = Modifier.verticalScroll(rememberScrollState()).padding(top = inset, bottom = 14.dp)
                val gap = Arrangement.spacedBy(12.dp)
                if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
                    Column(Modifier.weight(1f).then(scroll)) { editor() }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = inset, bottom = 14.dp)) { preview() }
                } else Column(Modifier.fillMaxSize().then(scroll), verticalArrangement = gap) {
                    editor()
                    preview()
                }
            }
        }
    }
}

@Composable
private fun ChatModeContent(mode: Int, content: @Composable () -> Unit) {
    // Change the editor immediately so the outgoing editor cannot receive input or publish
    // while its replacement animates in.
    val previous = remember { mutableIntStateOf(mode) }
    val direction = remember(mode) { mode.compareTo(previous.intValue) }
    val progress = remember(mode) { Animatable(if (direction == 0) 1f else 0f) }
    SideEffect { previous.intValue = mode }
    LaunchedEffect(progress) { if (progress.value < 1f) progress.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
    Box(Modifier.fillMaxSize().graphicsLayer {
        alpha = .40f + .60f * progress.value
        translationX = (1f - progress.value) * direction * 18.dp.toPx()
    }) { content() }
}

@Composable
private fun ModeSwitch(chat: ChatSession, modifier: Modifier, selected: Int, switch: (Boolean) -> Unit) {
    val focus = LocalFocusManager.current
    val modes = listOf("手动输入", "监控模板", "语音翻译")
    fun choose(index: Int) {
        if (index == selected || chat.locked) return
        if (!chat.liveWeb) chat.setLive(false)
        focus.clearFocus()
        if (index != 2) chat.edit(chat.input.copy(telemetry = index == 1))
        switch(index == 2)
    }
    BoxWithConstraints(modifier) {
        if (maxWidth / LocalDensity.current.fontScale < 216.dp) {
            var open by remember { mutableStateOf(false) }
            CompactAction(modes[selected] + " ▾", enabled = !chat.locked) { open = true }
            DropdownMenu(open, onDismissRequest = { open = false }) {
                modes.forEachIndexed { i, label ->
                    DropdownMenuItem({ Text(label) }, onClick = { open = false; choose(i) })
                }
            }
        } else Row(Modifier.widthIn(max = 320.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            modes.forEachIndexed { i, label ->
                CompactChoice(label, i == selected, Modifier.weight(1f), enabled = !chat.locked) { choose(i) }
            }
        }
    }
}

@Composable
private fun ManualChat(tools: PocketSession, openTarget: () -> Unit, network: NetworkAccess,
                       request: (Delivery) -> Unit, modes: @Composable RowScope.() -> Unit) {
    val chat = tools.chat
    val target = tools.osc.target
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val editorVisible = tools.ui.page == Page.TEXT
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val initialMessage = remember { chat.history.lastOrNull()?.id ?: 0L }
    val history = rememberLazyListState()
    var field by remember { mutableStateOf(TextFieldValue(chat.input.plain, TextRange(chat.input.plain.length))) }
    var warning by remember(chat.revision) { mutableStateOf("") }
    var options by remember(tools.ui.page) { mutableStateOf(false) }
    var languageSettings by remember(tools.ui.page) { mutableStateOf(false) }
    var voiceInput by rememberSaveable { mutableStateOf(false) }
    var pendingVoice by remember { mutableStateOf<DictationTake?>(null) }
    var voiceNotice by remember { mutableStateOf("") }
    var speechPreview by remember { mutableStateOf("") }
    var speechStatus by remember { mutableStateOf("") }
    var showSpeechSendStatus by remember { mutableStateOf(false) }
    val voiceConsent = VoiceConsent(target, chat.translate, chat.translationLanguage, chat.showOriginal)
    var voiceLive by remember(voiceConsent, editorVisible, voiceInput) { mutableStateOf(false) }
    var voiceAuto by remember(voiceConsent, editorVisible, voiceInput) { mutableStateOf(false) }
    var confirmVoice by remember(voiceConsent, tools.ui.page) { mutableStateOf<VoiceSendOption?>(null) }
    val dictation = tools.dictation
    val recording = dictation?.busy == true
    if (languageSettings) TranslationDialog(tools) { languageSettings = false }
    val editorFocus = remember { FocusRequester() }
    var resumeEditing by remember { mutableStateOf(false) }
    LaunchedEffect(options, chat.locked, resumeEditing, voiceInput) {
        if (resumeEditing && !options && !chat.locked) {
            resumeEditing = false
            if (!voiceInput && editorFocus.requestFocus()) keyboard?.show()
        }
    }
    val unlocked = !chat.locked && !chat.busyManual
    val committed = field.composition == null && !chat.composing && field.text == chat.input.plain && warning.isEmpty()
    val canStartLive = chat.automaticChatAvailable && unlocked && committed && !voiceInput && (!chat.translate || chat.translationReady)
    val toggleLive = liveAction(tools, network, openTarget, canStartLive)
    val problem = chat.problem
    val valid = unlocked && committed && !recording && problem.isEmpty()
    val count = field.text.length
    val lines = chatLines(field.text)
    val formatted = chat.translate || chat.split
    val issue = warning.ifEmpty { if (chat.input.plain.isBlank()) "" else problem }
    val canSend = valid && target.endpoint != null
    val canUseOptions = canSend && chat.singlePageOptions
    fun edit(next: TextFieldValue) {
        if (chat.locked && !chat.busyManual || chat.input.telemetry ||
            field.composition == null && field.text != chat.input.plain) return
        val composing = next.composition != null
        // Selection moves are local. Finishing composition can commit without changing the text.
        if (next.text == field.text && composing == (field.composition != null) && composing == chat.composing) {
            field = next
            return
        }
        warning = editProblem(next.text)
        if (warning.isNotEmpty()) {
            if (composing) chat.editManual(next.text, composing = true)
            else if (chat.composing) {
                field = TextFieldValue(chat.input.plain, TextRange(chat.input.plain.length))
                chat.cancelManualComposition()
            }
            return
        }
        field = next
        chat.editManual(next.text, composing)
    }
    fun send() {
        if (canSend) request(Delivery.POST) else if (valid && target.endpoint == null) openTarget()
    }
    fun phrase(value: String) {
        options = false
        if (target.endpoint == null) { openTarget(); return }
        network.request(notifications = false) {
            if (tools.osc.target == target && value in tools.phrases.items && !chat.busyManual) chat.sendPhrase(value)
        }
    }
    fun cancelVoice() {
        pendingVoice?.live?.close()
        pendingVoice = null
        tools.cancelDictation()
    }
    fun switchInput() {
        voiceNotice = ""
        showSpeechSendStatus = false
        if (voiceInput) {
            cancelVoice()
            voiceInput = false
            resumeEditing = true
        } else {
            keyboard?.hide()
            focus.clearFocus()
            field = if (field.text == chat.input.plain) field.copy(composition = null)
                else TextFieldValue(chat.input.plain, TextRange(chat.input.plain.length))
            chat.cancelManualComposition()
            if (chat.live && !chat.liveWeb) {
                chat.setLive(false)
                voiceNotice = "已关闭键盘实时显示。"
            }
            voiceInput = true
        }
    }
    val canEnableVoice = unlocked && editorVisible && voiceInput && !chat.live && chat.automaticChatAvailable &&
        !tools.benchmarkRunning && (!chat.translate || chat.translationReady)
    val consentToken = remember(voiceConsent, editorVisible, voiceInput) { Any() }
    val currentVoiceConsent by rememberUpdatedState(consentToken)
    var editorAttached by remember { mutableStateOf(false) }
    val currentlyCanEnableVoice by rememberUpdatedState(canEnableVoice)
    val currentDictation by rememberUpdatedState(dictation)
    if (editorVisible && voiceInput) confirmVoice?.let { option ->
        VoicePublishDialog(option, target, chat.translationLabel.takeIf { chat.translate },
            dismiss = { confirmVoice = null }) {
            confirmVoice = null
            network.request(notifications = false) {
                if (editorAttached && currentVoiceConsent === consentToken && currentlyCanEnableVoice &&
                    currentDictation?.busy != true && tools.ui.page == Page.TEXT && tools.osc.target == target &&
                    chat.translate == voiceConsent.translate && chat.translationLanguage == voiceConsent.language &&
                    chat.showOriginal == voiceConsent.original && tools.lanGranted) {
                    if (option == VoiceSendOption.LIVE) voiceLive = true else voiceAuto = true
                }
            }
        }
    }
    fun toggleVoice(option: VoiceSendOption) {
        when {
            option == VoiceSendOption.LIVE && voiceLive -> {
                voiceLive = false
                pendingVoice?.live?.close()
            }
            option == VoiceSendOption.AUTO && voiceAuto -> voiceAuto = false
            canEnableVoice && !recording -> if (target.endpoint == null) openTarget() else confirmVoice = option
        }
    }
    LaunchedEffect(tools, focused) {
        if (!focused && tools.dictation != null) cancelVoice()
    }
    if (editorVisible && voiceInput) DisposableEffect(tools) {
        editorAttached = true
        onDispose { editorAttached = false; cancelVoice() }
    }
    LaunchedEffect(dictation, pendingVoice) {
        if (dictation == null && pendingVoice != null) cancelVoice()
    }
    val partial = dictation?.partial.orEmpty()
    val take = pendingVoice
    val liveSnapshot = take?.outbound?.takeIf {
        editorVisible && focused && voiceLive && voiceInput && take.live != null && dictation === take.recording &&
            take.recording.isHeld && take.recording.stage == VoiceDictation.Stage.RECORDING && chat.maySendSpeech(it)
    }
    LaunchedEffect(take, liveSnapshot, partial) {
        if (liveSnapshot != null && partial.isNotBlank() && editProblem(partial).isEmpty()) {
            take?.live?.offer(liveSnapshot.copy(text = partial))
        }
    }
    LaunchedEffect(dictation, dictation?.stage) {
        val take = pendingVoice ?: return@LaunchedEffect
        if (dictation !== take.recording || tools.dictation !== dictation || tools.ui.page != Page.TEXT ||
            !voiceInput || tools.screen?.hasWindowFocus() != true) return@LaunchedEffect
        when (dictation.stage) {
            VoiceDictation.Stage.COMPLETE -> {
                val spoken = dictation.original.trim()
                val next = take.draft.insert(chat.draftRevision, chat.input.plain, spoken)
                val auto = voiceAuto && take.auto && take.outbound != null
                val submitted = auto && chat.postSpeech(checkNotNull(take.outbound), spoken, take.live) {
                    val fallback = take.draft.insert(chat.draftRevision, chat.input.plain, spoken)
                    if (!chat.live && !chat.composing && !chat.input.telemetry && fallback != null &&
                        editProblem(fallback.text).isEmpty()) {
                        chat.editManual(fallback.text, composing = false)
                        if (editorVisible && voiceInput) {
                            field = TextFieldValue(fallback.text, TextRange(fallback.cursor))
                            voiceNotice = "发送未完成，文字已保留在草稿。"
                        }
                        true
                    } else false
                }
                showSpeechSendStatus = submitted
                voiceNotice = when {
                    submitted -> dictation.notice
                    chat.live -> "实时显示已开启，本次识别未写入草稿。"
                    !unlocked || chat.composing || next == null -> "草稿已变更，本次识别未写入。"
                    malformedText(next.text) -> "识别结果包含无效字符，本次未写入。"
                    editProblem(next.text).isNotEmpty() -> editProblem(next.text)
                    else -> {
                        edit(TextFieldValue(next.text, TextRange(next.cursor)))
                        if (auto) "未能自动发送，文字已保留在草稿。"
                        else dictation.notice.ifEmpty { "已转成文字，确认后发送。" }
                    }
                }
                cancelVoice()
            }
            VoiceDictation.Stage.FAILED -> {
                voiceNotice = dictation.notice
                cancelVoice()
            }
            else -> Unit
        }
    }
    LaunchedEffect(chat.input.plain) {
        if (field.composition == null && field.text != chat.input.plain)
            field = TextFieldValue(chat.input.plain, TextRange(chat.input.plain.length))
    }
    if (editorVisible) DisposableEffect(chat) {
        onDispose {
            if (field.composition != null) field = TextFieldValue(chat.input.plain, TextRange(chat.input.plain.length))
            chat.cancelManualComposition()
        }
    }
    LaunchedEffect(chat.history.lastOrNull()?.id) {
        if (chat.history.isNotEmpty()) history.scrollToItem(0)
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(top = LocalToolHeaderInset.current)) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val available = maxHeight / scale
        val tight = available < 300.dp
        val inline = available < 126.dp && maxWidth / scale >= 440.dp
        val switches: @Composable (Modifier) -> Unit = { modifier ->
            ManualSwitches(chat, modifier, canStartLive, toggleLive,
                voice = if (voiceInput) VoiceInputOptions(voiceLive, voiceAuto, recording, canEnableVoice, ::toggleVoice) else null
            ) { languageSettings = true }
        }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (tight) 2.dp else 6.dp)) {
            if (available >= 190.dp) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                modes()
                if (chat.publishing) TextButton(onClick = chat::stop) { Text("停止广播") }
                else Box {
                    TextButton(onClick = { options = true }, enabled = unlocked && !recording,
                        contentPadding = PaddingValues(horizontal = 4.dp)) { Text("发送选项") }
                    DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                        DropdownMenuItem(text = { Text("填入草稿") }, enabled = canUseOptions,
                            onClick = { options = false; resumeEditing = true; request(Delivery.DRAFT) })
                        DropdownMenuItem(text = { Text("定时广播") }, enabled = canUseOptions && chat.automaticChatAvailable,
                            onClick = { options = false; request(Delivery.REPEAT) })
                        DropdownMenuItem(text = { Text("清空草稿") }, enabled = count > 0 || warning.isNotEmpty(),
                            onClick = { options = false; warning = ""; edit(TextFieldValue()) })
                        DropdownMenuItem(text = {
                            Text("翻译设置 · ${chat.translationLabel}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }, onClick = { options = false; languageSettings = true })
                        DropdownMenuItem(text = { Text("发送偏好与常用语设置") }, onClick = {
                            options = false; focus.clearFocus(); tools.ui.page = Page.SETTINGS
                        })
                        if (tight && tools.phrases.items.isNotEmpty()) {
                            HorizontalDivider()
                            for (value in tools.phrases.items) DropdownMenuItem(
                                text = { Text("发送 · " + value, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                onClick = { phrase(value) })
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                if (available >= 205.dp && chat.history.isNotEmpty()) {
                    LazyColumn(Modifier.fillMaxSize(), state = history, reverseLayout = true,
                        contentPadding = PaddingValues(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        items(chat.history.asReversed(), key = { it.id }) { message ->
                            val enter = remember(message.id) {
                                Animatable(if (message.id > initialMessage && message == chat.history.last()) 0f else 1f)
                            }
                            LaunchedEffect(message.id) { if (enter.value < 1f) enter.animateTo(1f, tween(300)) }
                            Row(Modifier.fillMaxWidth().animateItem(fadeInSpec = null).graphicsLayer {
                                alpha = enter.value
                                translationY = (1f - enter.value) * 16.dp.toPx()
                                transformOrigin = TransformOrigin(1f, 1f)
                                scaleX = .94f + .06f * enter.value
                                scaleY = scaleX
                            }, horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.Bottom) {
                                TextButton(onClick = {
                                    scope.launch { clipboard.setClipEntry(ClipData.newPlainText("消息", message.text).toClipEntry()) }
                                }) { Text("复制") }
                                Surface(shape = RoundedCornerShape(topStart = 18.dp, topEnd = 6.dp, bottomEnd = 18.dp, bottomStart = 18.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.widthIn(max = 330.dp)) {
                                    Text(message.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer, lineHeight = 21.sp)
                                }
                            }
                        }
                    }
                } else if (!tight) Note("发送的消息会显示在这里")
            }
            if (!tight) {
                if (tools.phrases.items.isEmpty()) TextButton(onClick = {
                    focus.clearFocus(); tools.ui.page = Page.SETTINGS
                }) { Text("添加常用语") }
                else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Note("常用语")
                    LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(tools.phrases.items, key = { it }) { value ->
                            SuggestionChip(onClick = { phrase(value) }, enabled = unlocked && !recording,
                                modifier = Modifier.widthIn(max = 220.dp),
                                label = { Text(value.lineSequence().first(), maxLines = 1, overflow = TextOverflow.Ellipsis) })
                        }
                    }
                }
            }
            if (!inline) switches(Modifier.fillMaxWidth())
            if (!tight && (chat.translate || chat.live || chat.livePreview.isNotEmpty())) {
                val hint = if (chat.liveWeb) "网页实时显示" else if (chat.live) "正在公开更新" else "发送时翻译"
                Text(hint + (if (chat.translate) " · ${chat.translationLabel} ›" else "") +
                    (if (chat.livePreview.isEmpty()) "" else "  ${chat.livePreview}"),
                    Modifier.fillMaxWidth().clickable(enabled = unlocked && chat.translate) { languageSettings = true },
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (voiceInput && available >= 142.dp && (field.text.isNotBlank() || speechPreview.isNotBlank())) {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer) {
                    Text(speechPreview.ifBlank { field.text }, Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        maxLines = if (tight) 1 else 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
            }
            val voiceStatus = voiceNotice.ifEmpty {
                if (showSpeechSendStatus && tight) chat.output else speechStatus.takeIf { recording }.orEmpty()
            }
            if (voiceInput && voiceStatus.isNotEmpty()) Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(voiceStatus, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (inline) switches(Modifier.wrapContentWidth().align(Alignment.CenterVertically))
                ManualInputModeButton(voiceInput, enabled = !chat.publishing, onClick = ::switchInput)
                if (voiceInput) ManualDictationField(Modifier.weight(1f), tools, editorVisible && focused && unlocked,
                    dictation, notice = { voiceNotice = it }, finish = {
                        tools.finishDictation()
                        pendingVoice?.live?.close()
                    }, cancel = {
                        if (pendingVoice != null) voiceNotice = "已取消语音输入。"
                        cancelVoice()
                    }) {
                    if (chat.live) {
                        voiceNotice = "请先关闭实时显示，再进行语音输入。"
                        false
                    } else if (chat.composing || field.text != chat.input.plain) {
                        voiceNotice = "草稿正在更新，请重新按住说话。"
                        false
                    } else if (tools.startDictation(live = voiceLive)) {
                        val run = checkNotNull(tools.dictation)
                        val snapshot = chat.speechDraft("")
                        val live = if (voiceLive && snapshot != null) chat.speechPublication(active = {
                            run.isHeld && tools.dictation === run && tools.ui.page == Page.TEXT && voiceInput && voiceLive
                        }) { text, status ->
                            speechPreview = text
                            speechStatus = status
                        } else null
                        pendingVoice = DictationTake(
                            run,
                            DictationDraft(chat.draftRevision, field.text, field.selection.start, field.selection.end),
                            snapshot, live, voiceAuto)
                        voiceNotice = ""
                        showSpeechSendStatus = false
                        true
                    } else {
                        voiceNotice = "当前无法录音，请检查麦克风权限和语音会话。"
                        false
                    }
                } else OutlinedTextField(field, ::edit, modifier = Modifier.weight(1f).focusRequester(editorFocus).onPreviewKeyEvent { event ->
                    val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
                    if (!enter || !(event.isCtrlPressed || event.isMetaPressed)) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0 && field.composition == null) send()
                    true
                }, enabled = !chat.publishing, readOnly = chat.sending && !chat.busyManual,
                    placeholder = { Text("输入消息…") }, shape = RoundedCornerShape(18.dp), minLines = 1,
                    maxLines = if (tight) 1 else if (available < 350.dp) 2 else 4,
                    isError = issue.isNotEmpty(),
                    textStyle = MaterialTheme.typography.bodyLarge)
                if (chat.busyManual) OutlinedButton(onClick = chat::stop) { Text("取消发送") }
                else Button(onClick = ::send, enabled = valid, modifier = Modifier.heightIn(min = 54.dp),
                    shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(horizontal = if (voiceInput) 14.dp else 16.dp)) {
                    Icon(painterResource(R.drawable.ic_send), "发送一次", Modifier.size(20.dp))
                }
            }
            if (available >= 155.dp) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                if (target.endpoint == null && !tight) TextButton(onClick = openTarget,
                    contentPadding = PaddingValues(horizontal = 2.dp)) { Text("设置 OSC 目标") }
                else Note(if (formatted) "原文 $lines 行" else "$lines / $LINE_LIMIT 行", !formatted && lines > LINE_LIMIT)
                Note(if (formatted) "$count / $EDITOR_LIMIT · 每页 $CHAT_LIMIT" else "$count / $CHAT_LIMIT", !formatted && count > CHAT_LIMIT)
            }
            if (!tight) {
                val status = warning.ifEmpty { if (chat.sending && !chat.busyManual) "正在发送…" else chat.output.ifEmpty { issue } }
                if (status.isNotEmpty()) Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Note(status, error = issue.isNotEmpty() || status.contains("失败"))
                }
                Spacer(Modifier.height(3.dp))
            }
        }
    }
}

@Composable
private fun TelemetryEditor(chat: ChatSession, modes: @Composable RowScope.() -> Unit) {
    val input = chat.input
    val enabled = !chat.locked
    val focus = remember { FocusRequester() }
    var warning by remember(chat.revision) { mutableStateOf("") }
    var value by remember { mutableStateOf(TextFieldValue(input.template, TextRange(input.template.length))) }
    LaunchedEffect(input.template) {
        if (value.text != input.template) value = TextFieldValue(input.template, TextRange(input.template.length))
    }
    fun edit(next: TextFieldValue, source: String = value.text) {
        if (chat.locked || !chat.input.telemetry || source != chat.input.template) return
        warning = editProblem(next.text)
        if (warning.isNotEmpty()) return
        chat.edit(chat.input.copy(template = next.text))
        value = next
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        modes()
        TextButton(onClick = { edit(TextFieldValue()); focus.requestFocus() },
            enabled = enabled && (value.text.isNotEmpty() || warning.isNotEmpty()),
            contentPadding = PaddingValues(horizontal = 4.dp)) { Text("清空") }
    }
    OutlinedTextField(value, { edit(it) }, enabled = !chat.publishing, readOnly = chat.sending,
        modifier = Modifier.fillMaxWidth().focusRequester(focus), minLines = 3, maxLines = 7,
        shape = RoundedCornerShape(14.dp), label = { Text("编辑监控模板") },
        placeholder = { Text("点下方字段插入实时数据") }, isError = warning.isNotEmpty())
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((key, title) in fields) CompactAction(title, enabled = enabled) {
            val token = "{" + key + "}"
            val current = chat.input.template
            val sel = if (value.text == current) value.selection else TextRange(current.length)
            edit(TextFieldValue(current.replaceRange(sel.min, sel.max, token), TextRange(sel.min + token.length)), current)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CompactAction("默认模板", enabled = enabled) {
            edit(TextFieldValue(DEFAULT_TEMPLATE, TextRange(DEFAULT_TEMPLATE.length)), chat.input.template)
        }
        CompactAction("精简模板", enabled = enabled) {
            edit(TextFieldValue(SHORT_TEMPLATE, TextRange(SHORT_TEMPLATE.length)), chat.input.template)
        }
        ChatSoundSwitch(chat)
    }
    if (warning.isNotEmpty()) Note(warning, error = true)
}

@Composable
internal fun ChatSoundSwitch(chat: ChatSession) {
    CompactSwitch("发送提示音", chat.input.sound, enabled = !chat.locked) {
        chat.edit(chat.input.copy(sound = !chat.input.sound))
    }
}

@Composable
internal fun IntervalMenu(chat: ChatSession) {
    var show by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { show = true }, enabled = !chat.locked) { Text("每 " + chat.input.seconds + " 秒  ▾") }
        DropdownMenu(show, { show = false }) {
            for (n in intervals) DropdownMenuItem({ Text("每 " + n + " 秒") }, onClick = {
                show = false
                chat.edit(chat.input.copy(seconds = n))
            })
        }
    }
}

@Composable
private fun StopBroadcast(chat: ChatSession) {
    Button(onClick = chat::stop, modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("停止广播") }
}

@Composable
internal fun ChatPanel(tools: PocketSession, openTarget: () -> Unit, network: NetworkAccess) {
    PreviewPanel(tools, openTarget, deliveryAction(tools, network), compact = true)
}

@Composable
private fun PreviewPanel(tools: PocketSession, openTarget: () -> Unit, request: (Delivery) -> Unit, compact: Boolean) {
    val chat = tools.chat
    val preview = chat.preview
    val valid = chat.problem.isEmpty() && !chat.locked
    val focus = LocalFocusManager.current
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("VRChat 聊天框", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            if (compact) TextButton(onClick = { focus.clearFocus(); tools.ui.page = Page.TEXT }) { Text("编辑文字  ›") }
            else Note("${preview.length} / $CHAT_LIMIT", preview.length > CHAT_LIMIT)
        }
        Text(preview.ifBlank { "输入后在这里预览" }, Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.background, RoundedCornerShape(12.dp)).padding(12.dp),
            fontSize = 14.sp, lineHeight = 20.sp, maxLines = LINE_LIMIT)
        if (tools.osc.target.endpoint == null) OutlinedButton(onClick = openTarget, modifier = Modifier.fillMaxWidth()) {
            Text("设置 OSC 目标")
        } else if (chat.publishing) StopBroadcast(chat)
        else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val padding = PaddingValues(horizontal = 4.dp)
            OutlinedButton(onClick = { request(Delivery.DRAFT) }, enabled = valid && chat.singlePageOptions,
                modifier = Modifier.weight(1f), contentPadding = padding) { Text("填入草稿") }
            OutlinedButton(onClick = { request(Delivery.POST) }, enabled = valid,
                modifier = Modifier.weight(1f), contentPadding = padding) { Text("发送一次") }
            Button(onClick = { request(Delivery.REPEAT) }, enabled = valid && chat.singlePageOptions && chat.automaticChatAvailable,
                modifier = Modifier.weight(1f), contentPadding = padding) { Text("定时广播") }
        }
        val status = chat.output.ifEmpty { chat.problem }
        Note(status.ifEmpty { "草稿在游戏内确认。发送和广播对其他玩家可见。" },
            error = !chat.input.telemetry && status.isNotEmpty() && status == chat.problem && preview.isNotBlank())
    }
}

/** One-off sends use the current draft immediately. Starting a background repeat still needs confirmation. */
@Composable
private fun deliveryAction(tools: PocketSession, network: NetworkAccess): (Delivery) -> Unit {
    val chat = tools.chat
    val target = tools.osc.target
    val revision = chat.revision
    val focus = LocalFocusManager.current
    var confirmRepeat by remember(revision, target, chat.locked) { mutableStateOf(false) }
    fun send(mode: Delivery, expectedTarget: OscTarget, expectedRevision: Long) {
        if (mode == Delivery.REPEAT || chat.input.telemetry) focus.clearFocus()
        network.request(notifications = mode == Delivery.REPEAT) {
            if (tools.osc.target == expectedTarget && chat.revision == expectedRevision) chat.send(mode)
        }
    }
    if (confirmRepeat && !chat.locked && chat.problem.isEmpty()) {
        AlertDialog(onDismissRequest = { confirmRepeat = false }, title = { Text("开启定时广播？") },
            text = { BlurDialogBackground(); Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(chat.preview)
                Note("发送至 ${target.label}，其他玩家可见。每 ${chat.input.seconds} 秒发送，锁屏后仍会继续。")
            } }, confirmButton = { Button(onClick = {
                confirmRepeat = false
                send(Delivery.REPEAT, target, revision)
            }) { Text("开启广播") } },
            dismissButton = { TextButton(onClick = { confirmRepeat = false }) { Text("取消") } })
    }
    return { mode ->
        if (mode == Delivery.REPEAT) confirmRepeat = true
        else send(mode, tools.osc.target, chat.revision)
    }
}
