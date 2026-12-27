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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private const val REPOSITORY = "https://github.com/ccc007ccc/PocketOSC"

@Composable
internal fun SettingsPage(tools: PocketSession, openTarget: () -> Unit, openWeb: () -> Unit) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    fun link(url: String) {
        try { uri.openUri(url) }
        catch (_: IllegalArgumentException) { Toast.makeText(context, "没有可打开链接的浏览器。", Toast.LENGTH_SHORT).show() }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 660.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PhraseSettings(tools.phrases)
            Panel {
                Text("发送偏好", fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("发送提示音", Modifier.weight(1f))
                    Switch(tools.chat.input.sound, { tools.chat.edit(tools.chat.input.copy(sound = it)) },
                        enabled = !tools.chat.locked)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("定时广播间隔", Modifier.weight(1f))
                    IntervalMenu(tools.chat)
                }
                if (tools.chat.locked) Note("发送或广播结束后可以修改偏好。")
            }
            Panel {
                Text("连接与权限", fontWeight = FontWeight.SemiBold)
                Note("当前 OSC 目标 · " + tools.osc.target.label)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = openTarget) { Text("选择目标设备") }
                    OutlinedButton(onClick = openWeb) { Text("网页控制") }
                }
                BackgroundHelp()
            }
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
