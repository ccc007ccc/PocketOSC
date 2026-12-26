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
import io.pocketfbt.pose.files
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
                Note("下载一个就能开始追踪。模型保存在手机上，可离线使用。")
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
                    Text("管理模型", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 19.sp)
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

@Composable
private fun ModelList(a: MainActivity, close: () -> Unit) {
    var removing by remember { mutableStateOf<PoseModels?>(null) }
    for (model in PoseModels.values()) {
        val state = a.models[model]
        val selected = state.ready && a.ui.model == model
        val total = remember(model) { model.files.sumOf { it.bytes } }
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(model.label, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp)
                    Note(when (model) {
                        PoseModels.FULL -> "均衡 · 推荐首次使用"
                        PoseModels.LITE -> "轻量 · 省空间"
                        PoseModels.FIT1 -> "小空间 · 支持头部出框"
                    })
                }
                when (state.phase) {
                    ModelPhase.READY -> if (selected) {
                        Text("已选用", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp,
                            modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(18.dp))
                                .padding(horizontal = 14.dp, vertical = 8.dp))
                    } else Button(onClick = { a.selectModel(model); close() }) { Text("使用") }
                    ModelPhase.DOWNLOADING -> OutlinedButton(onClick = { a.models.pause(model) }) { Text("暂停") }
                    ModelPhase.CHECKING, ModelPhase.VERIFYING -> Note("校验中…")
                    ModelPhase.REMOVING -> Note("移除中…")
                    ModelPhase.PAUSING -> Note("暂停中…")
                    ModelPhase.FAILED, ModelPhase.MISSING -> Button(onClick = { a.models.download(model) }) {
                        Text(when {
                            state.error.isNotEmpty() -> "重试"
                            state.bytes > 0 -> "继续"
                            else -> "下载"
                        })
                    }
                }
            }
            if (model == PoseModels.FIT1) Note("需高通 HTP V79，已验证骁龙 8 Elite。仅限非商业使用。")
            AnimatedVisibility(state.busy || (!state.ready && state.bytes > 0)) {
                ModelProgress(state, total)
            }
            if (state.error.isNotEmpty()) Note(state.error, error = true)
            if (state.ready || (!state.busy && state.bytes > 0)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.ready) Note("已下载 · ${size(total)}")
                    Spacer(Modifier.weight(1f))
                    if (selected && a.ui.cameraOpen) Note("相机使用中")
                    else if (state.phase != ModelPhase.REMOVING) TextButton(onClick = { removing = model }) {
                        Text(if (state.ready) "移除" else "清除进度", color = MaterialTheme.colorScheme.error)
                    }
                }
            } else if (!state.busy) Note(size(total))
        }
    }
    removing?.let { model ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("移除 ${model.label}？") },
            text = { Text("将清除 ${size(a.models[model].bytes)} 的本地文件。需要时可重新下载。") },
            confirmButton = { TextButton(onClick = { removing = null; a.removeModel(model) }) {
                Text("移除", color = MaterialTheme.colorScheme.error)
            } }, dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } })
    }
}

@Composable
private fun ModelProgress(state: ModelState, total: Long) {
    val fraction = (state.bytes.toFloat() / total).coerceIn(0f, 1f)
    val animated by animateFloatAsState(fraction, tween(160), label = "model download")
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LinearProgressIndicator({ animated }, Modifier.fillMaxWidth())
        Row {
            Note("${size(state.bytes)} / ${size(total)}")
            Spacer(Modifier.weight(1f))
            Note((if (state.phase == ModelPhase.MISSING) "已暂停 · " else "") + "${(100 * fraction).toInt()}%")
        }
    }
}
