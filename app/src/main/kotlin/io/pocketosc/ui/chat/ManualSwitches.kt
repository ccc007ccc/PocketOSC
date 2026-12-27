package io.pocketosc.ui.chat

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.pocketosc.MainActivity
import io.pocketosc.Page
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.chat.ChatSession
import io.pocketosc.ui.CompactSwitch
import io.pocketosc.ui.NetworkAccess

/** Local live display stops when this editor is left or the app goes to the background. */
@Composable
internal fun liveAction(tools: PocketSession, network: NetworkAccess, openTarget: () -> Unit,
                        canStart: Boolean): () -> Unit {
    val chat = tools.chat
    val target = tools.osc.target
    val revision = chat.revision
    val lifecycle = (LocalActivity.current as MainActivity).lifecycle
    val visible = tools.ui.page == Page.TEXT
    var visit by remember { mutableIntStateOf(0) }
    val expectedVisit = visit
    val allowed by rememberUpdatedState(canStart)

    if (visible) DisposableEffect(chat, lifecycle, target) {
        fun leave() {
            visit++
            if (chat.live && !chat.liveWeb) chat.setLive(false)
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) leave()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            leave()
        }
    }

    fun current() = visit == expectedVisit && tools.ui.page == Page.TEXT && chat.revision == revision &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && tools.osc.target == target &&
        !chat.live && !chat.locked && !chat.busyManual && allowed

    return {
        when {
            chat.live -> chat.setLive(false)
            current() -> if (target.endpoint == null) openTarget() else network.request(notifications = false) {
                if (current() && chat.takeEditor(false)) chat.setLive(true)
            }
        }
    }
}
@Composable
internal fun ManualSwitches(chat: ChatSession, modifier: Modifier, canStartLive: Boolean,
                            toggleLive: () -> Unit, voice: VoiceInputOptions? = null,
                            settings: () -> Unit) {
    val enabled = !chat.locked && !chat.busyManual && voice?.recording != true
    BoxWithConstraints(modifier) {
        val dense = maxWidth / LocalDensity.current.fontScale < (if (voice == null) 220.dp else 280.dp)
        // Wrap when the user increases the system font scale or resizes the Quest panel.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(if (dense) 4.dp else 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val live = stringResource(R.string.chat_live)
            if (voice == null) CompactSwitch(live, chat.live, chat.live || canStartLive, dense, toggleLive)
            else {
                CompactSwitch(live, voice.live, voice.live || !voice.recording, dense) { voice.toggle(VoiceSendOption.LIVE) }
                CompactSwitch(stringResource(R.string.chat_auto), voice.auto, voice.auto || !voice.recording, dense) {
                    voice.toggle(VoiceSendOption.AUTO)
                }
            }
            CompactSwitch(stringResource(R.string.chat_translate), chat.translate, enabled, dense) {
                if (!chat.translate && !chat.translationReady) settings() else chat.enableTranslation(!chat.translate)
            }
            CompactSwitch(stringResource(R.string.chat_split), chat.split, enabled, dense) { chat.enableSplit(!chat.split) }
        }
    }
}
