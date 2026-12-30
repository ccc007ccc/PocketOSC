package io.pocketosc.ui.quest

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.broadcastPresets
import io.pocketosc.chat.Delivery
import io.pocketosc.chat.LINE_LIMIT
import io.pocketosc.chat.editProblem
import io.pocketosc.chat.fields
import io.pocketosc.ui.CompactAction
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.NetworkAccess
import io.pocketosc.ui.Note
import io.pocketosc.ui.Panel
import io.pocketosc.ui.PrimaryAction
import io.pocketosc.ui.StatusNote
import io.pocketosc.ui.chat.ChatSoundSwitch
import io.pocketosc.ui.chat.IntervalMenu
import io.pocketosc.ui.chat.deliveryAction
import io.pocketosc.ui.notice

/** A template can be prepared offline. Sending requires fresh samples for the fields in use. */
@Composable
internal fun BroadcastEditor(tools: PocketSession, openTarget: () -> Unit,
                             network: NetworkAccess, connect: (() -> Unit)?) {
    val chat = tools.chat
    val input = chat.input
    val editorBusy = chat.live || chat.composing || tools.dictation?.busy == true
    val enabled = !chat.locked && !editorBusy
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val request = deliveryAction(tools, network, telemetry = true)
    var warning by remember(chat.revision) { mutableStateOf("") }
    var value by remember { mutableStateOf(TextFieldValue(input.template, TextRange(input.template.length))) }
    LaunchedEffect(input.template) {
        if (value.text != input.template) value = TextFieldValue(input.template, TextRange(input.template.length))
    }
    fun edit(next: TextFieldValue, source: String = value.text) {
        if (!enabled || chat.locked || source != chat.input.template) return
        warning = editProblem(next.text)
        if (warning.isNotEmpty()) return
        if (next.text != source) {
            if (!chat.takeEditor(true)) return
            chat.edit(chat.input.copy(template = next.text))
        }
        value = next
    }
    val source = input.copy(telemetry = true)
    val problem = chat.problemFor(source)
    val valid = enabled && warning.isEmpty() && problem.isEmpty() && value.composition == null
    val preview = chat.previewFor(source)
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.quest_template), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { edit(TextFieldValue()); focus.requestFocus() },
                enabled = enabled && (value.text.isNotEmpty() || warning.isNotEmpty())) {
                Text(stringResource(R.string.action_clear))
            }
        }
        OutlinedTextField(value, { edit(it) }, enabled = enabled, modifier = Modifier.fillMaxWidth().focusRequester(focus),
            minLines = 3, maxLines = 7, shape = RoundedCornerShape(16.dp),
            textStyle = MaterialTheme.typography.bodyMedium, isError = warning.isNotEmpty())
        if (warning.isNotEmpty()) StatusNote(warning, error = true)
        if (editorBusy) Note(stringResource(R.string.quest_busy))
        Note(stringResource(R.string.quest_insert))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((key, title) in fields) CompactAction(notice(title), enabled = enabled) {
                val token = "{$key}"
                val current = chat.input.template
                val sel = if (value.text == current) value.selection else TextRange(current.length)
                edit(TextFieldValue(current.replaceRange(sel.min, sel.max, token), TextRange(sel.min + token.length)), current)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((_, label, text) in broadcastPresets) {
                TextButton(onClick = { edit(TextFieldValue(text, TextRange(text.length))) }, enabled = enabled) {
                    Text(notice(label))
                }
            }
        }
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.quest_preview), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Note("${preview.length} / $CHAT_LIMIT", preview.length > CHAT_LIMIT)
        }
        Text(preview.ifBlank { stringResource(R.string.quest_preview_blank) }, Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(14.dp)).padding(14.dp),
            fontSize = 14.sp, lineHeight = 20.sp, maxLines = LINE_LIMIT)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            ChatSoundSwitch(chat)
            IntervalMenu(chat)
        }
        if (chat.publishing) {
            PrimaryAction(stringResource(R.string.stop_broadcast), icon = Glyph.Stop, stop = true, action = chat::stop)
        } else if (source.needsHeart && tools.heart.bpm == null) {
            if (connect != null) OutlinedButton(onClick = { focusManager.clearFocus(); connect() },
                modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.heart_title)) }
        } else if (source.needsDevice && !tools.monitor.running && !tools.monitor.ready) {
            if (connect != null) OutlinedButton(onClick = { focusManager.clearFocus(); connect() },
                modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.quest_start)) }
        } else if (tools.osc.target.endpoint == null) {
            PrimaryAction(stringResource(R.string.choose_target), icon = Glyph.Target, action = openTarget)
        } else {
            PrimaryAction(stringResource(R.string.chat_repeat), enabled = valid && chat.automaticChatAvailable, icon = Glyph.Radio) {
                request(Delivery.REPEAT)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { request(Delivery.DRAFT) }, enabled = valid, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.chat_draft))
                }
                TextButton(onClick = { request(Delivery.POST) }, enabled = valid, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.chat_send))
                }
            }
        }
        val status = if (input.telemetry && (chat.locked || problem.isEmpty())) chat.output else problem
        if (status.isNotBlank()) StatusNote(status, error = status == problem && tools.monitor.ready)
        else Note(stringResource(R.string.quest_publish))
    }
}
