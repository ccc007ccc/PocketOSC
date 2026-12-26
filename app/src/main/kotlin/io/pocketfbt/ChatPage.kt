package io.pocketfbt

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ChatPage(tools: PocketSession, wide: Boolean, openTarget: () -> Unit, network: NetworkAccess) {
    val chat = tools.chat
    val manual = !chat.input.telemetry
    var warning by remember(chat.revision) { mutableStateOf("") }
    val request = deliveryAction(tools, network)
    val canSend = !chat.locked && chat.problem.isEmpty() && warning.isEmpty()
    val gap = Arrangement.spacedBy(12.dp)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val short = maxHeight < 345.dp
        val tight = maxHeight < 216.dp
        val editor: @Composable () -> Unit = {
            Panel {
                Editor(chat, short, tight, warning, { warning = it }) {
                    if (tools.osc.target.endpoint == null) openTarget() else request(Delivery.POST)
                }
                if (manual && !wide) ManualActions(tools, canSend, openTarget, request)
            }
        }
        val options: @Composable () -> Unit = {
            if (manual) Panel {
                if (wide) {
                    ManualActions(tools, canSend, openTarget, request)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                ManualOptions(tools, canSend, request)
            } else PreviewPanel(tools, openTarget, request, compact = false)
        }
        val scroll = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 14.dp)
        if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
            Column(Modifier.weight(1f).then(scroll)) { editor() }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 14.dp)) { options() }
        } else Column(Modifier.fillMaxSize().then(scroll), verticalArrangement = gap) {
            editor()
            options()
        }
    }
}

@Composable
private fun Editor(chat: ChatSession, short: Boolean, tight: Boolean, warning: String,
                   warn: (String) -> Unit, post: () -> Unit) {
    val input = chat.input
    val manual = !input.telemetry
    val enabled = !chat.locked
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    fun chooseMode(telemetry: Boolean) {
        if (chat.locked || telemetry == chat.input.telemetry) return
        focusManager.clearFocus()
        chat.edit(chat.input.copy(telemetry = telemetry))
    }
    var value by remember(manual) { mutableStateOf(TextFieldValue(input.editor, TextRange(input.editor.length))) }
    LaunchedEffect(input.editor) {
        if (value.text != input.editor) value = TextFieldValue(input.editor, TextRange(input.editor.length))
    }
    fun edit(next: TextFieldValue) {
        if (chat.locked || input.telemetry != chat.input.telemetry || value.text != chat.input.editor) return
        if (next.text != value.text) {
            val error = editProblem(next.text)
            warn(error)
            if (error.isNotEmpty()) return
            chat.edit(chat.input.edit(next.text))
        }
        value = next
    }
    if (!manual || !tight) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(manual, { chooseMode(false) }, { Text("手动输入") }, enabled = enabled)
            FilterChip(!manual, { chooseMode(true) }, { Text("监控模板") }, enabled = enabled)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                edit(TextFieldValue())
                focus.requestFocus()
                warn("")
            }, enabled = enabled && (value.text.isNotEmpty() || warning.isNotEmpty()), contentPadding = PaddingValues(horizontal = 4.dp)) { Text("清空") }
        }
    }
    val lines = chatLines(value.text)
    val long = value.text.length > CHAT_LIMIT
    val many = lines > LINE_LIMIT
    val ink = MaterialTheme.colorScheme
    val fieldLines = when { !manual -> 3; tight -> 1; short -> 2; else -> 4 }
    OutlinedTextField(value, ::edit, enabled = !chat.publishing, readOnly = chat.sending,
        modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
            val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
            if (!manual || !enter || !(event.isCtrlPressed || event.isMetaPressed)) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0 &&
                enabled && value.composition == null && chat.problem.isEmpty() && warning.isEmpty()) post()
            true
        }, minLines = fieldLines, maxLines = if (!manual) 7 else if (short) fieldLines else 6,
        shape = RoundedCornerShape(14.dp), textStyle = if (manual) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
        label = { Text(if (manual) "VRChat 聊天框" else "编辑监控模板") },
        placeholder = { Text(if (manual) "输入想说的话…" else "点下方字段插入实时数据") },
        colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = ink.surfaceContainerLow,
            unfocusedContainerColor = ink.surfaceContainerLow), isError = warning.isNotEmpty() || manual && (long || many))
    if (manual) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Note("$lines / $LINE_LIMIT 行", many)
            Note("${value.text.length} / $CHAT_LIMIT", long)
        }
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((key, title) in fields) AssistChip(onClick = {
                val field = "{$key}"
                val sel = value.selection
                val text = value.text.replaceRange(sel.min, sel.max, field)
                edit(TextFieldValue(text, TextRange(sel.min + field.length)))
            }, enabled = enabled, label = { Text(title, fontSize = 12.sp) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { chat.edit(chat.input.copy(template = DEFAULT_TEMPLATE)) }, enabled = enabled) { Text("默认模板") }
            TextButton(onClick = { chat.edit(chat.input.copy(template = SHORT_TEMPLATE)) }, enabled = enabled) { Text("精简模板") }
        }
    }
    if (warning.isNotEmpty()) Note(warning, error = true)
}

@Composable
private fun ManualActions(tools: PocketSession, valid: Boolean, openTarget: () -> Unit, request: (Delivery) -> Unit) {
    val chat = tools.chat
    val target = tools.osc.target
    if (target.endpoint == null) Button(onClick = openTarget, modifier = Modifier.fillMaxWidth()) {
        Text("设置 OSC 目标")
    } else if (chat.publishing) StopBroadcast(chat)
    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = { request(Delivery.DRAFT) }, enabled = valid, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 6.dp)) { Text("填入草稿") }
        Button(onClick = { request(Delivery.POST) }, enabled = valid, modifier = Modifier.weight(1.25f),
            contentPadding = PaddingValues(horizontal = 6.dp)) {
            Icon(painterResource(R.drawable.ic_send), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("发送一次")
        }
    }
    val issue = chat.problem.takeIf { chat.input.plain.isNotEmpty() }.orEmpty()
    val status = when {
        chat.sending -> "正在发送…"
        chat.output.isNotEmpty() -> chat.output
        issue.isNotEmpty() -> issue
        target.endpoint == null -> "填写运行 VRChat 的设备地址即可发送，无需连接 ADB。"
        else -> "草稿在游戏内确认，直接发送对其他玩家可见。"
    }
    Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Note(status, error = issue.isNotEmpty() && status == issue)
    }
}

@Composable
private fun ManualOptions(tools: PocketSession, valid: Boolean, request: (Delivery) -> Unit) {
    val chat = tools.chat
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("发送选项", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        SoundSwitch(chat)
    }
    if (!chat.publishing) Row(verticalAlignment = Alignment.CenterVertically) {
        IntervalMenu(chat)
        Spacer(Modifier.weight(1f))
        OutlinedButton(onClick = { request(Delivery.REPEAT) },
            enabled = tools.osc.target.endpoint != null && valid) { Text("定时广播") }
    }
}

@Composable
private fun SoundSwitch(chat: ChatSession) {
    Text("提示音", fontSize = 14.sp)
    Spacer(Modifier.width(8.dp))
    Switch(chat.input.sound, { chat.edit(chat.input.copy(sound = it)) }, enabled = !chat.locked)
}

@Composable
private fun IntervalMenu(chat: ChatSession) {
    var show by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { show = true }, enabled = !chat.locked) { Text("每 ${chat.input.seconds} 秒  ▾") }
        DropdownMenu(show, { show = false }) {
            for (n in intervals) DropdownMenuItem({ Text("每 $n 秒") }, onClick = {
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
        if (!compact) Row(verticalAlignment = Alignment.CenterVertically) {
            IntervalMenu(chat)
            Spacer(Modifier.weight(1f))
            SoundSwitch(chat)
        }
        if (tools.osc.target.endpoint == null) OutlinedButton(onClick = openTarget, modifier = Modifier.fillMaxWidth()) {
            Text("设置 OSC 目标")
        } else if (chat.publishing) StopBroadcast(chat)
        else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val padding = PaddingValues(horizontal = 4.dp)
            OutlinedButton(onClick = { request(Delivery.DRAFT) }, enabled = valid,
                modifier = Modifier.weight(1f), contentPadding = padding) { Text("填入草稿") }
            OutlinedButton(onClick = { request(Delivery.POST) }, enabled = valid,
                modifier = Modifier.weight(1f), contentPadding = padding) { Text("发送一次") }
            Button(onClick = { request(Delivery.REPEAT) }, enabled = valid,
                modifier = Modifier.weight(1f), contentPadding = padding) { Text("定时广播") }
        }
        val status = chat.output.ifEmpty { chat.problem }
        Note(status.ifEmpty { "草稿在游戏内确认。发送和广播对其他玩家可见。" },
            error = !chat.input.telemetry && status.isNotEmpty() && status == chat.problem && preview.isNotBlank())
    }
}

/** All entry points confirm the same text and target, including after a permission prompt. */
@Composable
private fun deliveryAction(tools: PocketSession, network: NetworkAccess): (Delivery) -> Unit {
    val chat = tools.chat
    val target = tools.osc.target
    val revision = chat.revision
    val focus = LocalFocusManager.current
    var confirmation by remember(revision, target, chat.locked) { mutableStateOf<Delivery?>(null) }
    fun send(mode: Delivery) {
        if (mode == Delivery.REPEAT || chat.input.telemetry) focus.clearFocus()
        network.request(notifications = mode == Delivery.REPEAT) {
            if (target == tools.osc.target && revision == chat.revision) chat.send(mode)
        }
    }
    confirmation?.takeIf { !chat.locked && chat.problem.isEmpty() }?.let { mode ->
        val repeat = mode == Delivery.REPEAT
        AlertDialog(onDismissRequest = { confirmation = null }, title = { Text(if (repeat) "开启定时广播？" else "公开发送一次？") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(chat.preview)
                Note("发送至 ${target.label}，其他玩家可见。" + if (repeat) "每 ${chat.input.seconds} 秒发送，锁屏后仍会继续。" else "")
            } }, confirmButton = { Button(onClick = { confirmation = null; send(mode) }) { Text(if (repeat) "开启广播" else "发送") } },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("取消") } })
    }
    return { mode ->
        if (mode == Delivery.DRAFT) send(mode) else confirmation = mode
    }
}
