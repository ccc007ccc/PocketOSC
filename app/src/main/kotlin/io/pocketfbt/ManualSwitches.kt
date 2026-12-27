package io.pocketfbt

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.activity.compose.LocalActivity

/** Local live display stops when this editor is left or the app goes to the background. */
@Composable
internal fun liveAction(tools: PocketSession, network: NetworkAccess, openTarget: () -> Unit,
                        canStart: Boolean): () -> Unit {
    val chat = tools.chat
    val target = tools.osc.target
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

    fun current() = visit == expectedVisit && tools.ui.page == Page.TEXT && !chat.input.telemetry &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && tools.osc.target == target &&
        !chat.live && !chat.locked && !chat.busyManual && allowed

    return {
        when {
            chat.live -> chat.setLive(false)
            current() -> if (target.endpoint == null) openTarget() else network.request(notifications = false) {
                if (current()) chat.setLive(true)
            }
        }
    }
}
@Composable
internal fun ManualSwitches(chat: ChatSession, modifier: Modifier, canStartLive: Boolean,
                            toggleLive: () -> Unit, voice: VoiceInputOptions? = null,
                            settings: () -> Unit) {
    val enabled = !chat.locked && !chat.busyManual && voice?.recording != true
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (voice == null) CompactSwitch("实时显示", chat.live, chat.live || canStartLive, toggleLive)
        else {
            CompactSwitch("实时显示", voice.live, voice.live || !voice.recording) { voice.toggle(VoiceSendOption.LIVE) }
            CompactSwitch("自动发送", voice.auto, voice.auto || !voice.recording) { voice.toggle(VoiceSendOption.AUTO) }
        }
        CompactSwitch("翻译", chat.translate, enabled) {
            if (!chat.translate && !chat.translationReady) settings() else chat.enableTranslation(!chat.translate)
        }
        CompactSwitch("智能拆分", chat.split, enabled) { chat.enableSplit(!chat.split) }
    }
}
