package io.pocketfbt

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.activity.compose.LocalActivity

/** The pager keeps adjacent pages composed. Consent belongs to one visit and one destination,
 * not to the lifetime of the pager or to the position of the switches when the IME resizes it. */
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
    var confirm by remember(visit, target, revision, canStart) { mutableStateOf(false) }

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
        chat.revision == revision && !chat.live && !chat.locked && !chat.busyManual && allowed

    if (confirm && visible && target.endpoint != null) {
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text("开启实时显示？") }, text = {
            BlurDialogBackground()
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("发送至 ${target.label}")
                Text("当前草稿和之后的编辑内容无需点发送就会公开，其他玩家可见，无法可靠撤回。")
                Note(if (chat.translate) "实时翻译为${chat.translationLabel}。停用翻译会停止实时显示。" else "将公开输入原文。")
                Note("离开手动输入页或退到后台后停止更新。")
            }
        }, confirmButton = {
            Button(onClick = {
                confirm = false
                if (current()) network.request(notifications = false) {
                    if (current()) chat.setLive(true)
                }
            }) { Text("开启实时显示") }
        }, dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
    }
    return {
        when {
            chat.live -> chat.setLive(false)
            current() -> if (target.endpoint == null) openTarget() else confirm = true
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
            val canEnable = voice.canEnable && !voice.recording
            CompactSwitch("实时显示", voice.live, voice.live || canEnable) { voice.toggle(VoiceSendOption.LIVE) }
            CompactSwitch("自动发送", voice.auto, voice.auto || canEnable) { voice.toggle(VoiceSendOption.AUTO) }
        }
        CompactSwitch("翻译", chat.translate, enabled) {
            if (!chat.translate && !chat.translationReady) settings() else chat.enableTranslation(!chat.translate)
        }
        CompactSwitch("智能拆分", chat.split, enabled) { chat.enableSplit(!chat.split) }
    }
}
