package io.pocketfbt

import android.widget.Toast
import android.os.storage.StorageManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.pocketfbt.components.Phase
import io.pocketfbt.translation.MT_COMPONENT
import io.pocketfbt.translation.MT_SOURCE
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val targets = mapOf("zh" to "中文", "en" to "英语", "ja" to "日语", "ko" to "韩语")
private enum class ModelAction { DOWNLOAD, CANCEL, REMOVE }

private fun modelSize(bytes: Long) = if (bytes >= 1L shl 30) {
    String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0)
} else String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)

@Composable
internal fun TranslationDialog(tools: PocketSession, close: () -> Unit) {
    val library = tools.components
    val model = library.catalog[MT_COMPONENT]
    var action by remember { mutableStateOf<ModelAction?>(null) }
    // Keep the notification permission launcher alive after dismissing the download confirmation.
    val activity = LocalActivity.current as? MainActivity ?: tools.screen
    val notify = activity?.let { networkAction(it, localNetwork = false) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BlurDialogBackground()
        val colors = MaterialTheme.colorScheme
        Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(24.dp),
            color = colors.background, contentColor = colors.onSurface) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("离线翻译", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = close) { Text("返回") }
                }
                TranslationSettings(tools, close)
                ComponentCard(library, MT_COMPONENT, "GGUF · Q4_K_M · ${modelSize(model.installedBytes)}",
                    download = { action = ModelAction.DOWNLOAD },
                    notice = "腾讯官方翻译模型，不含语音识别。下载后校验 SHA-256，不会自动启用翻译。",
                    confirm = { action = if (it) ModelAction.CANCEL else ModelAction.REMOVE })
                if (library.backgroundLimited && library[MT_COMPONENT].requested) {
                    Note("系统限制了后台下载，请保持应用在前台。中断后可继续。", error = true)
                }
                ModelSource()
            }
        }
    }
    action?.let { ConfirmModelAction(tools, it, notify) { action = null } }
}

@Composable
private fun TranslationSettings(tools: PocketSession, close: () -> Unit) {
    val chat = tools.chat
    val state = tools.components[MT_COMPONENT]
    val ready = state.ready && chat.translationReady
    val active = chat.translate
    var language by rememberSaveable(chat.translationLanguage) {
        mutableStateOf(chat.translationLanguage.takeIf { it in targets } ?: "en")
    }
    var original by rememberSaveable(chat.showOriginal) { mutableStateOf(chat.showOriginal) }
    val edited = language != chat.translationLanguage || original != chat.showOriginal
    fun applySettings(enable: Boolean) {
        if (chat.locked || enable && (!tools.components[MT_COMPONENT].ready || !chat.translationReady)) return
        if (edited) chat.configureTranslation(language, original)
        if (enable) chat.enableTranslation(true)
        close()
    }

    Panel {
        Text("输入语言：自动识别", fontWeight = FontWeight.SemiBold)
        Note("手动输入在手机上翻译，不需要麦克风。请选择一种目标语言。")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((code, label) in targets) {
                FilterChip(selected = language == code, onClick = { language = code },
                    label = { Text(label) }, enabled = !chat.locked)
            }
        }
        Row(Modifier.fillMaxWidth().toggleable(original, enabled = !chat.locked, role = Role.Switch) { original = it },
            verticalAlignment = Alignment.CenterVertically) {
            Text("随译文显示原文", Modifier.weight(1f))
            Switch(checked = original, onCheckedChange = null, enabled = !chat.locked)
        }
        if (original) Note("发到游戏时，其他玩家也会看到原文。")
        when {
            state.ready && !ready -> Note("模型已安装，但当前设备或应用版本不支持原生翻译引擎，无法启用。", error = true)
            state.phase == Phase.MISSING || state.phase == Phase.FAILED -> Note("模型尚未安装，请先在下方下载并完成校验。")
            state.phase == Phase.CHECKING || state.busy -> Note("请等待模型安装和校验完成。")
            active && ready -> Note("翻译已启用。停用后，手动发送将使用原文。")
        }
        if (chat.locked) Note("发送或广播结束后可以修改翻译设置。")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            if (active) {
                TextButton(enabled = !chat.locked, onClick = {
                    if (!chat.locked) { chat.enableTranslation(false); close() }
                }) { Text("停用翻译") }
            } else if (edited) {
                TextButton(enabled = !chat.locked, onClick = { applySettings(false) }) { Text("仅保存设置") }
            }
            Button(enabled = !chat.locked && (if (active) edited else ready), onClick = { applySettings(!active) }) {
                Text(when { active -> "保存设置"; edited -> "保存并启用"; else -> "启用翻译" })
            }
        }
    }
}

@Composable
private fun ModelSource() {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    TextButton(onClick = {
        try { uri.openUri(MT_SOURCE) }
        catch (_: IllegalArgumentException) { Toast.makeText(context, "没有可打开链接的浏览器。", Toast.LENGTH_SHORT).show() }
    }) { Text("查看模型来源与许可 · Hugging Face") }
}

@Composable
private fun ConfirmModelAction(tools: PocketSession, action: ModelAction, notify: NetworkAccess?, dismiss: () -> Unit) {
    val library = tools.components
    val state = library[MT_COMPONENT]
    val model = library.catalog[MT_COMPONENT]
    val context = LocalContext.current
    val free by produceState<Long?>(null, action) {
        if (action == ModelAction.DOWNLOAD) value = withContext(Dispatchers.IO) {
            val storage = context.getSystemService(StorageManager::class.java)
            val dir = context.noBackupFilesDir
            val free = dir.usableSpace
            runCatching { maxOf(free, storage.getAllocatableBytes(storage.getUuidForPath(dir))) }.getOrDefault(free)
        }
    }
    val insufficient = free?.let { it < state.remaining } == true
    fun inUse() = library[MT_COMPONENT].installed && (tools.chat.translate || tools.chat.locked)
    val allowed = when (action) {
        ModelAction.DOWNLOAD -> notify != null && free != null && !insufficient &&
            (state.phase == Phase.MISSING || state.phase == Phase.FAILED)
        ModelAction.CANCEL -> state.canPause
        ModelAction.REMOVE -> state.removable && !inUse()
    }
    val label = when (action) {
        ModelAction.DOWNLOAD -> if (state.resumable) "继续下载" else "下载"
        ModelAction.CANCEL -> "取消下载"
        ModelAction.REMOVE -> if (state.installed) "移除模型" else "清除进度"
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("$label · ${model.title}？") }, text = {
        BlurDialogBackground()
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (action) {
                ModelAction.DOWNLOAD -> {
                    Text("大文件：完整下载 ${modelSize(model.transferBytes)}，安装后占用 ${modelSize(model.installedBytes)}。")
                    if (state.resumable) Note("还需下载 ${modelSize(state.remaining)}。若下载源不支持续传，将从头下载。")
                    Note("建议使用 Wi-Fi。使用或切换到移动网络可能产生流量费用。")
                    free?.let { Note("本机可用 ${modelSize(it)}。" + if (insufficient) "空间不足，请清理后重试。" else "",
                        error = insufficient) }
                    Note("来源：腾讯 tencent/Hy-MT3-1.8B-GGUF。下载和使用前请阅读并遵守模型许可。")
                    ModelSource()
                }
                ModelAction.CANCEL -> Text("将丢弃未完成的下载。要保留进度，请返回选择「暂停」。")
                ModelAction.REMOVE -> {
                    Text("将删除 ${modelSize(state.disk)} 的本地文件。以后使用需重新下载。")
                    if (inUse()) Note("请等待发送结束并停用翻译后再移除。", error = true)
                }
            }
        }
    }, confirmButton = {
        TextButton(enabled = allowed, onClick = {
            when (action) {
                ModelAction.DOWNLOAD -> notify?.invoke { library.download(MT_COMPONENT) }
                ModelAction.CANCEL -> library.cancel(MT_COMPONENT)
                ModelAction.REMOVE -> if (inUse() || !library.remove(MT_COMPONENT)) {
                    Toast.makeText(context, "模型正在使用或状态已变，请稍后重试。", Toast.LENGTH_SHORT).show()
                }
            }
            dismiss()
        }) { Text(label) }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("返回") } })
}
