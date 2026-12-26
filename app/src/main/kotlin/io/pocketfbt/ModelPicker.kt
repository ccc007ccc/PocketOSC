package io.pocketfbt

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.pocketfbt.pose.PoseModels
import io.pocketfbt.pose.componentId
import io.pocketfbt.components.*
import androidx.compose.runtime.saveable.rememberSaveable
import java.util.Locale

private fun size(bytes: Long) = String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)

@Composable
internal fun FirstModel(a: MainActivity) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        if (a.models.checking) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            Column(Modifier.widthIn(max = 540.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.model_title), fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Note("选择一个模型即可。自动下载缺少的运行库，相同组件只下载一次。")
                ModelList(a) {}
            }
        }
    }
}

@Composable
internal fun ModelDialog(a: MainActivity, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val colors = MaterialTheme.colorScheme
        Surface(Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(24.dp),
            color = colors.background, contentColor = colors.onSurface) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text("模型与运行库", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    TextButton(onClick = close) { Text("完成") }
                }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (a.ui.active) Note("切换模型会停止追踪，需要重新校准。")
                    ModelList(a, close)
                }
            }
        }
    }
}

private data class Removal(val id: String, val cancel: Boolean)

@Composable
private fun ModelList(a: MainActivity, close: () -> Unit) {
    var removing by remember { mutableStateOf<Removal?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val library = a.tools.components
    val notify = networkAction(a, localNetwork = false)
    val download: (String) -> Unit = { id -> notify { library.download(id) } }
    if (library.backgroundLimited && library.downloadProgress() != null)
        Note("系统限制了后台下载，请保持应用在前台。中断后可以继续。", error = true)
    for (model in PoseModels.values()) {
        val id = model.componentId
        val description = when (model) {
            PoseModels.FULL -> "均衡 · 推荐首次使用"
            PoseModels.LITE -> "轻量 · 省空间"
            PoseModels.FIT1 -> "小空间 · 支持头部出框"
        }
        ComponentCard(library, id, description, download, selected = a.ui.model == model && a.models.ready(model),
            notice = if (model == PoseModels.FIT1) "需高通 HTP V79，已验证骁龙 8 Elite。仅限非商业使用。" else "",
            inUse = a.ui.model == model && a.ui.cameraOpen, select = { a.selectModel(model); close() },
            confirm = { removing = Removal(id, it) })
    }
    if (library.runtimes.isNotEmpty()) {
        val done = library.runtimes.count { library[it.id].ready }
        FilledTonalButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
            Text("共享运行库  $done/${library.runtimes.size}")
            Spacer(Modifier.weight(1f))
            Text(if (expanded) "收起  −" else "管理  +")
        }
        AnimatedVisibility(expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (runtime in library.runtimes) {
                    ComponentCard(library, runtime.id, "v" + runtime.version.replace("-", " · EP "), download,
                        confirm = { removing = Removal(runtime.id, it) })
                }
            }
        }
    }
    Note("本机组件共占用 ${size(library.disk)}。移除模型会保留共享运行库，可在上方单独清理。")
    removing?.let { action ->
        val id = action.id
        val title = library.catalog[id].title
        val state = library[id]
        val cancel = action.cancel
        AlertDialog(onDismissRequest = { removing = null },
            title = { Text(if (cancel) "取消下载 $title？" else "移除 $title？") },
            text = { Text(if (cancel) "清除未完成的进度，保留已安装和其他任务正在下载的组件。"
                else "将清除 ${size(state.disk)} 的本地文件。需要时可重新下载。") },
            confirmButton = { TextButton(onClick = {
                removing = null
                if (cancel) library.cancel(id) else {
                    val model = PoseModels.values().find { it.componentId == id }
                    if (model != null) a.removeModel(model) else library.remove(id)
                }
            }, enabled = if (cancel) state.canPause else state.removable) {
                Text(if (cancel) "取消下载" else "移除", color = MaterialTheme.colorScheme.error)
            } }, dismissButton = { TextButton(onClick = { removing = null }) { Text("返回") } })
    }
}

@Composable
internal fun ComponentCard(library: ComponentLibrary, id: String, description: String,
                          download: (String) -> Unit, notice: String = "",
                          selected: Boolean = false, inUse: Boolean = false, select: (() -> Unit)? = null,
                          confirm: (cancel: Boolean) -> Unit) {
    val spec = library.catalog[id]
    val state = library[id]
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(spec.title, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp)
                Note(description)
            }
            when {
                state.ready && select != null && !selected -> Button(onClick = select) { Text("使用") }
                state.ready -> Text(if (selected) "已选用" else "已安装", color = MaterialTheme.colorScheme.primary,
                    fontSize = 14.sp, modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
                state.canPause -> OutlinedButton(onClick = { library.pause(id) }) { Text("暂停") }
                state.phase == Phase.MISSING || state.phase == Phase.FAILED -> Button(onClick = { download(id) }) {
                    Text(when {
                        state.error.isNotEmpty() -> "重试"
                        state.resumable -> "继续"
                        state.installed -> "补齐"
                        else -> "下载"
                    })
                }
                else -> Note(when (state.phase) {
                    Phase.CHECKING, Phase.VERIFYING -> "校验中…"
                    Phase.PAUSING -> "暂停中…"
                    Phase.REMOVING -> "移除中…"
                    Phase.UNSUPPORTED -> "不可用"
                    else -> "下载中…"
                })
            }
        }
        if (notice.isNotEmpty()) Note(notice)
        if (!state.ready && spec.requires.isNotEmpty()) Note("依赖  " + library.dependencies(id))
        AnimatedVisibility(state.busy || state.resumable) {
            ComponentProgress(state)
        }
        if (state.error.isNotEmpty()) Note(state.error, error = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (!state.ready && !state.busy && !state.resumable && state.phase != Phase.UNSUPPORTED) {
                    Note("还需下载 ${size(state.remaining)}")
                }
                if (state.disk > 0) Note("本地 ${size(state.disk)}" + if (inUse) " · 相机使用中" else "")
                if (state.requiredBy.isNotEmpty()) Note("依赖方  " + state.requiredBy)
            }
            if (state.canPause) TextButton(onClick = { confirm(true) }) {
                Text("取消下载", color = MaterialTheme.colorScheme.error)
            } else if (!inUse && state.removable) TextButton(onClick = { confirm(false) }) {
                Text(if (state.installed) "移除" else "清除进度", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ComponentProgress(state: ComponentState) {
    val fraction = (state.bytes.toFloat() / state.total).coerceIn(0f, 1f)
    val animated by animateFloatAsState(fraction, tween(160), label = "component download")
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LinearProgressIndicator({ animated }, Modifier.fillMaxWidth())
        Row {
            Note(when (state.phase) {
                Phase.MISSING -> "已暂停"
                Phase.VERIFYING -> "校验中"
                else -> state.detail
            })
            Spacer(Modifier.weight(1f))
            Note("${(100 * fraction).toInt()}% · 剩余 ${size(state.remaining)}")
        }
        if (state.speed > 0 && state.phase == Phase.DOWNLOADING) {
            Note(if (state.speed < 1048576) "${state.speed / 1024} KiB/s" else "${size(state.speed)}/s")
        }
    }
}
