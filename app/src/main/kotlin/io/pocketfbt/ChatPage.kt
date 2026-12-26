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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal typealias NetworkAction = (() -> Unit) -> Unit

@Composable
internal fun ChatPage(tools: PocketSession, wide: Boolean, openTarget: () -> Unit, network: NetworkAction) {
    val scroll = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 14.dp)
    val gap = Arrangement.spacedBy(12.dp)
    if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
        Column(Modifier.weight(1f).then(scroll)) { Editor(tools.chat) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 14.dp)) {
            ChatPanel(tools, openTarget, network)
        }
    } else Column(Modifier.fillMaxSize().then(scroll), verticalArrangement = gap) {
        Editor(tools.chat)
        ChatPanel(tools, openTarget, network)
    }
}

@Composable
private fun Editor(chat: ChatSession) {
    val input = chat.input
    val enabled = !chat.locked
    val limit = if (input.telemetry) TEMPLATE_LIMIT else CHAT_LIMIT
    var value by remember(input.telemetry) { mutableStateOf(TextFieldValue(input.editor, TextRange(input.editor.length))) }
    LaunchedEffect(input.editor) {
        if (value.text != input.editor) value = TextFieldValue(input.editor, TextRange(input.editor.length))
    }
    fun edit(next: TextFieldValue) {
        if (!chat.locked && next.text.length <= limit && '\u0000' !in next.text) {
            if (input.telemetry != chat.input.telemetry || value.text != chat.input.editor) return
            value = next
            chat.edit(chat.input.edit(next.text))
        }
    }
    Panel {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!input.telemetry, { chat.edit(chat.input.copy(telemetry = false)) }, { Text("手写文字") }, enabled = enabled)
            FilterChip(input.telemetry, { chat.edit(chat.input.copy(telemetry = true)) }, { Text("监控模板") }, enabled = enabled)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { edit(TextFieldValue()) }, enabled = enabled && value.text.isNotEmpty()) { Text("清空") }
        }
        OutlinedTextField(value, ::edit, enabled = enabled, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 7,
            shape = RoundedCornerShape(14.dp), textStyle = MaterialTheme.typography.bodyMedium,
            label = { Text(if (input.telemetry) "编辑监控模板" else "发到聊天框的文字") },
            placeholder = { Text(if (input.telemetry) "点下方字段插入实时数据" else "无需连接头显") })
        if (input.telemetry) {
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
        } else Note("手写文字仅保留在本次会话，最多 144 个字符。")
    }
}

@Composable
internal fun ChatPanel(tools: PocketSession, openTarget: () -> Unit, network: NetworkAction, compact: Boolean = false) {
    val chat = tools.chat
    val target = tools.osc.target
    val input = chat.input
    val editable = !chat.locked
    val preview = chat.preview
    val valid = chat.problem.isEmpty() && editable
    val focus = LocalFocusManager.current
    val revision = chat.revision
    var confirmation by remember(revision, target, chat.locked) { mutableStateOf<Delivery?>(null) }
    fun send(mode: Delivery) {
        focus.clearFocus()
        network { if (target == tools.osc.target && revision == chat.revision) chat.send(mode) }
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("VRChat 聊天框", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            if (compact) TextButton(onClick = { focus.clearFocus(); tools.ui.page = Page.TEXT }) { Text("编辑文字  ›") }
            else Note("${preview.length} / $CHAT_LIMIT", preview.length > CHAT_LIMIT)
        }
        Text(preview.ifBlank { "输入后在这里预览" }, Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.background, RoundedCornerShape(12.dp)).padding(12.dp),
            fontSize = 14.sp, lineHeight = 20.sp)
        if (!compact) {
            var show by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box {
                    OutlinedButton(onClick = { show = true }, enabled = editable) { Text("每 ${input.seconds} 秒  ▾") }
                    DropdownMenu(show, { show = false }) {
                        for (n in intervals) DropdownMenuItem({ Text("每 $n 秒") }, onClick = {
                            show = false
                            chat.edit(chat.input.copy(seconds = n))
                        })
                    }
                }
                Spacer(Modifier.weight(1f))
                Text("提示音", fontSize = 14.sp)
                Spacer(Modifier.width(8.dp))
                Switch(input.sound, { chat.edit(chat.input.copy(sound = it)) }, enabled = editable)
            }
        }
        if (target.endpoint == null) OutlinedButton(onClick = openTarget, modifier = Modifier.fillMaxWidth()) {
            Text("设置 OSC 目标")
        } else if (chat.publishing) Button(onClick = chat::stop, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("停止广播") }
        else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val padding = PaddingValues(horizontal = 4.dp)
            OutlinedButton(onClick = { send(Delivery.DRAFT) }, enabled = valid,
                modifier = Modifier.weight(1f), contentPadding = padding) { Text("填入草稿") }
            OutlinedButton(onClick = { confirmation = Delivery.POST }, enabled = valid,
                modifier = Modifier.weight(1f), contentPadding = padding) { Text("发送一次") }
            Button(onClick = { confirmation = Delivery.REPEAT }, enabled = valid,
                modifier = Modifier.weight(1f), contentPadding = padding) { Text("定时广播") }
        }
        val status = chat.output.ifEmpty { chat.problem }
        Note(status.ifEmpty { "草稿在游戏内确认。发送和广播对其他玩家可见。" },
            error = !input.telemetry && status.isNotEmpty() && status == chat.problem && preview.isNotBlank())
    }
    confirmation?.takeIf { valid }?.let { mode ->
        val repeat = mode == Delivery.REPEAT
        AlertDialog(onDismissRequest = { confirmation = null }, title = { Text(if (repeat) "开启定时广播？" else "公开发送一次？") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(preview)
                Note("发送至 ${target.label}，其他玩家可见。" + if (repeat) "每 ${input.seconds} 秒发送，锁屏后仍会继续。" else "")
            } }, confirmButton = { Button(onClick = { confirmation = null; send(mode) }) { Text(if (repeat) "开启广播" else "发送") } },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("取消") } })
    }
}
