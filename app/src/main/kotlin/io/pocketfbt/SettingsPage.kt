package io.pocketfbt

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.pocketfbt.translation.WarmState

private const val REPOSITORY = "https://github.com/ccc007ccc/PocketOSC"

@Composable
internal fun SettingsPage(tools: PocketSession, openTarget: () -> Unit, openWeb: () -> Unit,
                          protectScreen: () -> Unit) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    fun link(url: String) {
        try { uri.openUri(url) }
        catch (_: IllegalArgumentException) { Toast.makeText(context, "没有可打开链接的浏览器。", Toast.LENGTH_SHORT).show() }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 660.dp).fillMaxSize().verticalScroll(rememberScrollState())
            .padding(top = LocalToolHeaderInset.current, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel {
                CompactSwitch(stringResource(R.string.screen_protection), checked = false, toggle = protectScreen)
                Note(stringResource(R.string.screen_protection_help))
            }
            PhraseSettings(tools.phrases)
            Panel {
                Text("发送偏好", fontWeight = FontWeight.SemiBold)
                ChatSoundSwitch(tools.chat)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("定时广播间隔", Modifier.weight(1f))
                    IntervalMenu(tools.chat)
                }
                if (tools.chat.locked) Note("发送或广播结束后可以修改偏好。")
            }
            Panel {
                Text("连接与权限", fontWeight = FontWeight.SemiBold)
                Note("当前 OSC 目标 · " + tools.osc.target.label)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = openTarget) { Text("选择目标设备") }
                    OutlinedButton(onClick = openWeb) { Text("网页控制") }
                }
                BackgroundHelp()
            }
            OfflineWarmupSettings(tools)
            Panel {
                Text("关于 PocketOSC", fontWeight = FontWeight.SemiBold)
                Note("版本 " + BuildConfig.VERSION_NAME)
                TextButton(onClick = { link(REPOSITORY) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Column {
                        Text("GitHub 仓库")
                        Note(REPOSITORY)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { link(REPOSITORY + "/releases") }) { Text("版本发布") }
                    TextButton(onClick = { link(REPOSITORY + "/issues") }) { Text("问题反馈") }
                }
            }
        }
    }
}

@Composable
private fun OfflineWarmupSettings(tools: PocketSession) {
    Panel {
        Text("离线模型预热", fontWeight = FontWeight.SemiBold)
        Note("自动预热默认关闭。第一次使用时按需装载，也可以提前手动预热。预热不会录音或联网，会占用内存。")
        WarmupControls(tools, speech = true)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        WarmupControls(tools, speech = false)
    }
}

@Composable
private fun WarmupControls(tools: PocketSession, speech: Boolean) {
    val automatic = tools.autoWarm(speech)
    val state by tools.warmState(speech).collectAsState()
    val installed = if (speech) tools.dictationReady else tools.translationModelReady
    val busy = state == WarmState.LOADING || state == WarmState.WARMING
    val label = if (speech) "语音识别" else "文字翻译"
    CompactSwitch("自动预热$label", automatic) { tools.setAutoWarm(speech, !automatic) }
    Note(if (speech) "后端 · " + tools.speechBackend.title else "后端 · CPU")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Note(when {
            !installed -> "请先安装并校验模型"
            state == WarmState.LOADING -> "正在装载模型…"
            state == WarmState.WARMING -> "正在运行预热推理…"
            state == WarmState.READY -> "推理已就绪"
            state == WarmState.FAILED -> if (automatic) "预热未完成，可关闭自动预热后重试" else "预热未完成，可重试"
            automatic -> "将在应用前台空闲时预热"
            else -> "尚未预热"
        }, error = state == WarmState.FAILED)
        if (!automatic) OutlinedButton(onClick = { tools.warmManually(speech) },
            enabled = tools.canWarm(speech) && !busy) { Text("预热$label") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun PhraseSettings(phrases: PhraseStore) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var original by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    fun edit(value: String?) {
        original = value
        draft = value.orEmpty()
        editing = true
    }
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("常用语", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            FilledTonalButton(onClick = { edit(null) }, enabled = phrases.items.size < PhraseStore.LIMIT) { Text("添加常用语") }
        }
        Note("手动输入页可以一键发送常用语。已保存 " + phrases.items.size + " / " + PhraseStore.LIMIT + " 条。")
        for (phrase in phrases.items) key(phrase) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(phrase, Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { edit(phrase) }) { Text("编辑") }
            }
        }
    }
    if (editing) {
        val issue = phrases.problem(original, draft)
        AlertDialog(onDismissRequest = { editing = false },
            title = { Text(if (original == null) "添加常用语" else "编辑常用语") },
            text = { BlurDialogBackground(); Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(draft, { if (it.length <= EDITOR_LIMIT) draft = it }, Modifier.fillMaxWidth(),
                    label = { Text("常用语内容") }, maxLines = 4, isError = draft.isNotBlank() && issue.isNotEmpty())
                Note(if (draft.isNotBlank() && issue.isNotEmpty()) issue else draft.trim().length.toString() + " / " + CHAT_LIMIT,
                    error = draft.isNotBlank() && issue.isNotEmpty())
                original?.let { value ->
                    TextButton(onClick = { phrases.remove(value); editing = false }) {
                        Text("删除常用语", color = MaterialTheme.colorScheme.error)
                    }
                }
            } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("取消") } },
            confirmButton = { Button(onClick = { if (phrases.save(original, draft)) editing = false }, enabled = issue.isEmpty()) {
                Text("保存常用语")
            } })
    }
}
