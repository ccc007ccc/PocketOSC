package io.pocketosc.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.pocketosc.Page
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.chat.ChatSession
import io.pocketosc.chat.Delivery
import io.pocketosc.chat.intervals
import io.pocketosc.ui.ActionMenu
import io.pocketosc.ui.MenuAction
import io.pocketosc.ui.BlurDialogBackground
import io.pocketosc.ui.CompactSwitch
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.NetworkAccess
import io.pocketosc.ui.Note
import io.pocketosc.ui.Symbol
import io.pocketosc.ui.notice

@Composable
internal fun ChatSoundSwitch(chat: ChatSession) {
    CompactSwitch(stringResource(R.string.chat_sound), chat.input.sound, enabled = !chat.locked) {
        chat.edit(chat.input.copy(sound = !chat.input.sound))
    }
}

@Composable
internal fun IntervalMenu(chat: ChatSession) {
    val seconds = chat.input.seconds
    var show by remember(chat.locked, seconds) { mutableStateOf(false) }
    val angle by animateFloatAsState(if (show) 180f else 0f, tween(180), label = "Interval arrow")
    val choices = intervals.map { n ->
        MenuAction(stringResource(R.string.chat_interval, n), checked = n == seconds) {
            if (!chat.locked && chat.input.seconds == seconds && n != seconds)
                chat.edit(chat.input.copy(seconds = n))
        }
    }
    ActionMenu(choices, show, { show = it }, width = 172.dp, enabled = !chat.locked) { open ->
        TextButton(onClick = open, enabled = !chat.locked, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text(stringResource(R.string.chat_interval, seconds), fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(5.dp))
            Symbol(Glyph.Down, Modifier.rotate(angle), size = 14.dp)
        }
    }
}

/** The same confirmation is used for the chat draft and the Quest template.
 * Keep the exact target and revision through any OS permission dialog. */
@Composable
internal fun deliveryAction(tools: PocketSession, network: NetworkAccess, telemetry: Boolean): (Delivery) -> Unit {
    val chat = tools.chat
    val target = tools.osc.target
    val revision = chat.revision
    val focus = LocalFocusManager.current
    val page = if (telemetry) Page.QUEST else Page.TEXT
    var confirmRepeat by remember(revision, target, chat.locked, tools.ui.page) { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    DisposableEffect(tools.ui.page) {
        visible = tools.ui.page == page
        onDispose { visible = false }
    }
    fun send(mode: Delivery) {
        if (mode == Delivery.REPEAT || telemetry) focus.clearFocus()
        network.request(notifications = mode == Delivery.REPEAT) {
            if (visible && tools.ui.page == page && tools.osc.target == target && chat.revision == revision)
                chat.sendFrom(telemetry, mode)
        }
    }
    val source = chat.input.copy(telemetry = telemetry)
    if (confirmRepeat && !chat.locked && chat.problemFor(source).isEmpty()) {
        AlertDialog(onDismissRequest = { confirmRepeat = false }, title = { Text(stringResource(R.string.chat_confirm)) },
            text = { BlurDialogBackground()
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(source.render(tools.monitor.reading))
                    Note(stringResource(R.string.chat_confirm_detail, notice(target.label), source.seconds))
                }
            }, confirmButton = { Button(onClick = {
                confirmRepeat = false
                send(Delivery.REPEAT)
            }) { Text(stringResource(R.string.chat_start_repeat)) } },
            dismissButton = { TextButton(onClick = { confirmRepeat = false }) { Text(stringResource(R.string.action_cancel)) } })
    }
    return { mode ->
        if (mode == Delivery.REPEAT) confirmRepeat = true else send(mode)
    }
}
