package io.pocketfbt

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.pocketfbt.components.Phase
import io.pocketfbt.translation.ASR_COMPONENT
import io.pocketfbt.translation.ASR_QNN_COMPONENT
import io.pocketfbt.translation.ASR_QNN_SOURCE
import io.pocketfbt.translation.ASR_SOURCE
import io.pocketfbt.translation.MT_COMPONENT
import io.pocketfbt.translation.MT_SOURCE
import io.pocketfbt.translation.SpeechBackend
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val targets = mapOf("zh" to "中文", "en" to "英语", "ja" to "日语", "ko" to "韩语")
private enum class ModelAction { DOWNLOAD, CANCEL, REMOVE }
private data class ModelRequest(val id: String, val action: ModelAction)

private fun modelSize(bytes: Long) = if (bytes >= 1L shl 30) {
    String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0)
} else String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)

private fun exactSize(bytes: Long) = "${modelSize(bytes)}（${String.format(Locale.ROOT, "%,d", bytes)} 字节）"

@Composable
internal fun TranslationDialog(tools: PocketSession, close: () -> Unit) {
    ModelsDialog(tools, speech = false, close = close)
}

@Composable
internal fun SpeechModelsDialog(tools: PocketSession, close: () -> Unit) {
    ModelsDialog(tools, speech = true, close = close)
}

@Composable
private fun ModelsDialog(tools: PocketSession, speech: Boolean, close: () -> Unit) {
    val library = tools.components
    val qnnSupported = tools.backendSupported(SpeechBackend.QNN)
    val ids = if (speech) listOf(ASR_COMPONENT, MT_COMPONENT) +
        listOfNotNull(ASR_QNN_COMPONENT.takeIf { qnnSupported || library[it].installed }) else listOf(MT_COMPONENT)
    var request by remember(speech) { mutableStateOf<ModelRequest?>(null) }
    var performance by remember { mutableStateOf(false) }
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
                    Text(if (speech) "语音翻译 · 离线模型" else "离线翻译", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = close) { Text("返回") }
                }
                if (speech) {
                    Note("语音输入只需安装一种识别后端的模型。语音翻译还需要文字翻译模型，与手动输入共用。下载不会启动录音。")
                } else TranslationSettings(tools, close)
                Panel {
                    Text("运行后端", style = MaterialTheme.typography.titleMedium)
                    if (speech) {
                        Text("语音识别 · " + tools.speechBackend.title)
                        if (qnnSupported) {
                            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (backend in SpeechBackend.entries) CompactChoice(backend.title,
                                    tools.speechBackend == backend,
                                    enabled = tools.backendReady(backend) && !tools.offlineBenchmarkBlocked) {
                                    tools.selectSpeechBackend(backend)
                                }
                            }
                            Note("安装并校验对应模型后可以切换。QNN 在 Hexagon 上执行音频编码和解码图，音频预处理和文字处理仍用 CPU。")
                        } else Note("当前设备或应用构建仅提供 CPU 语音识别。")
                    }
                    Note("文字翻译 · Hy-MT3 · CPU")
                    OutlinedButton(onClick = { performance = true }) { Text("测试离线性能") }
                }
                for (id in ids) {
                    val description = when (id) {
                        ASR_COMPONENT -> "语音识别 · CPU · GGUF Q8_0"
                        ASR_QNN_COMPONENT -> "语音识别 · NPU · 骁龙 8 Elite"
                        else -> "文字翻译 · CPU · GGUF Q4_K_M"
                    }
                    ComponentCard(library, id, "$description · ${modelSize(library.catalog[id].installedBytes)}",
                        download = { request = ModelRequest(it, ModelAction.DOWNLOAD) },
                        notice = when (id) {
                            ASR_COMPONENT -> "主模型和音频投影校验通过后一起安装。"
                            ASR_QNN_COMPONENT -> "复用身体追踪的 QNN 运行库。模型针对 SM8750／Hexagon V79 编译。"
                            else -> "腾讯官方翻译模型。下载后校验 SHA-256，不会自动启用翻译。"
                        },
                        confirm = { request = ModelRequest(id, if (it) ModelAction.CANCEL else ModelAction.REMOVE) })
                    ModelSource(id)
                }
                if (library.backgroundLimited && ids.any { library[it].requested }) {
                    Note("系统限制了后台下载，请保持应用在前台。中断后可继续。", error = true)
                }
            }
        }
    }
    request?.let { ConfirmModelAction(tools, it, notify) { request = null } }
    if (performance) OfflinePerformanceDialog(tools, speech) { performance = false }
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
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((code, label) in targets) {
                CompactChoice(label, language == code, enabled = !chat.locked) { language = code }
            }
        }
        CompactSwitch("随译文显示原文", original, enabled = !chat.locked) { original = !original }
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
private fun ModelSource(id: String) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val (source, publisher) = when (id) {
        ASR_COMPONENT -> ASR_SOURCE to "ggml-org"
        ASR_QNN_COMPONENT -> ASR_QNN_SOURCE to "Happenmasss"
        else -> MT_SOURCE to "腾讯"
    }
    TextButton(onClick = {
        try { uri.openUri(source) }
        catch (_: IllegalArgumentException) { Toast.makeText(context, "没有可打开链接的浏览器。", Toast.LENGTH_SHORT).show() }
    }) { Text("查看来源与许可 · $publisher · Hugging Face") }
}

@Composable
private fun ConfirmModelAction(tools: PocketSession, request: ModelRequest, notify: NetworkAccess?, dismiss: () -> Unit) {
    val (id, action) = request
    val library = tools.components
    val state = library[id]
    val model = library.catalog[id]
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var removing by remember { mutableStateOf(false) }
    val free by produceState<Long?>(null, request) {
        if (action == ModelAction.DOWNLOAD) value = withContext(Dispatchers.IO) {
            // Match ComponentStore's space check. These are raw files, not archives to unpack.
            context.noBackupFilesDir.usableSpace
        }
    }
    val insufficient = free?.let { it < state.remaining } == true
    fun inUse() = id == MT_COMPONENT && library[id].installed && (tools.chat.translate || tools.chat.locked)
    fun unavailable() = Toast.makeText(context, "模型正在使用或状态已变，请稍后重试。", Toast.LENGTH_SHORT).show()
    val allowed = when (action) {
        ModelAction.DOWNLOAD -> notify != null && free != null && !insufficient &&
            (state.phase == Phase.MISSING || state.phase == Phase.FAILED)
        ModelAction.CANCEL -> state.canPause
        ModelAction.REMOVE -> state.removable && !inUse() && !removing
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
                    Text("完整下载 ${exactSize(model.transferBytes)}，安装后占用 ${modelSize(model.installedBytes)}，无需另留解压空间。")
                    for (file in model.files) {
                        Note(if (model.files.size > 1) "${file.name}\n${exactSize(file.bytes)}" else file.name)
                    }
                    if (state.resumable) {
                        Note("本次还需下载并新增占用 ${exactSize(state.remaining)}。若下载源不支持续传，未完成的文件将从头下载。")
                    }
                    free?.let { Note("当前可用 ${exactSize(it)}。" + if (insufficient) "空间不足，请清理后重试。" else "",
                        error = insufficient) } ?: Note("正在检查可用空间…")
                    Note("建议使用 Wi-Fi。使用或切换到移动网络可能产生流量费用。")
                    if (id == ASR_QNN_COMPONENT) Note("首次安装还会下载所需的 QNN 运行库，已安装的运行库会复用。")
                    Note("下载和使用前请阅读模型及运行库的许可。")
                    ModelSource(id)
                }
                ModelAction.CANCEL -> Text("将丢弃未完成的下载。要保留进度，请返回选择「暂停」。")
                ModelAction.REMOVE -> {
                    Text("将删除 ${exactSize(state.disk)} 的本地文件。以后使用需重新下载。")
                    if (id != MT_COMPONENT) Note("只移除此识别模型。其他识别模型、文字翻译和共用的 QNN 运行库会保留。")
                    else if (state.installed) Note("移除后，所有使用此模型的离线翻译功能都将不可用。")
                    if (inUse()) Note("请等待发送结束并停用翻译后再移除。", error = true)
                }
            }
        }
    }, confirmButton = {
        TextButton(enabled = allowed, onClick = {
            when (action) {
                ModelAction.DOWNLOAD -> notify?.invoke { if (!library.download(id)) unavailable() }
                ModelAction.CANCEL -> if (!library.cancel(id)) unavailable()
                ModelAction.REMOVE -> {
                    removing = true
                    scope.launch {
                        if (inUse() || !tools.offline.removeOfflineModel(id)) unavailable()
                        dismiss()
                    }
                    return@TextButton
                }
            }
            dismiss()
        }) { Text(label) }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("返回") } })
}
