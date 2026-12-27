package io.pocketfbt

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.pocketfbt.components.Phase
import io.pocketfbt.pose.PoseModels
import io.pocketfbt.solve.PoseSolver.Smoothing

@Composable
internal fun TrackingPage(activity: MainActivity, wide: Boolean) {
    if (!activity.trackingCameraAvailable()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel {
                Text("使用手机进行身体追踪", style = MaterialTheme.typography.titleMedium)
                Note(if (LocalQuestWindow.current) "把手机固定在能拍到全身的位置。头显可以继续运行 VRChat 和接收 OSC。"
                     else "这台设备没有可用于身体追踪的相机。")
                Note("在手机 PocketOSC 顶栏开启「网页」，再用这台设备的浏览器打开手机显示的局域网地址，即可查看骨架、校准和停止追踪。")
            }
        }
        return
    }
    if (!activity.ui.cameraOpen && !activity.models.ready(activity.ui.model)) {
        FirstModel(activity)
        return
    }
    if (wide) Row(Modifier.fillMaxSize().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Viewfinder(activity, Modifier.weight(1f).fillMaxHeight())
        Controls(activity, Modifier.weight(1f))
    } else BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = (maxHeight - if (activity.ui.cameraOpen) 292.dp else 232.dp).coerceAtLeast(maxHeight * .32f)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Viewfinder(activity, Modifier.fillMaxWidth().height(height))
            Controls(activity, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Viewfinder(activity: MainActivity, modifier: Modifier) {
    val ui = activity.ui
    Box(modifier.clip(RoundedCornerShape(20.dp)).background(Color(0xff102e31))) {
        AndroidView(factory = { context ->
            FrameLayout(context).apply {
                for (child in listOf(activity.preview, activity.overlay)) {
                    (child.parent as? ViewGroup)?.removeView(child)
                    addView(child, -1, -1)
                }
            }
        }, modifier = Modifier.matchParentSize())
        if (!ui.cameraOpen) Column(Modifier.matchParentSize().background(Color(0xff102e31))
            .verticalScroll(rememberScrollState()).padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
            Text(ui.intro, color = Color.White, fontSize = 14.sp, lineHeight = 21.sp, textAlign = TextAlign.Center)
            Button(onClick = activity::requestPreview, colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xff6bf0ca), contentColor = Color(0xff062e29))) {
                Text(stringResource(if (ui.settingsNeeded) R.string.open_settings else R.string.open))
            }
        } else if (ui.stats.isNotBlank()) Text(ui.stats, Modifier.align(Alignment.TopCenter)
            .padding(8.dp).background(Color(0xb0001013), RoundedCornerShape(10.dp)).padding(7.dp),
            color = Color.White, fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Controls(a: MainActivity, modifier: Modifier) {
    val ui = a.ui
    val focus = LocalFocusManager.current
    var manage by rememberSaveable { mutableStateOf(false) }
    val gap = Arrangement.spacedBy(6.dp)
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp), verticalArrangement = gap) {
        Text(ui.status, fontSize = 14.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.primary)
        if (ui.active) {
            val progress by animateFloatAsState(ui.progress / 100f, label = "calibration")
            LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
        }
        if (ui.cameraOpen) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
            Button(onClick = { focus.clearFocus(); a.toggleTracking() }, Modifier.weight(1f), enabled = ui.ready || ui.active,
                colors = if (ui.active) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()) {
                Text(stringResource(when { ui.active -> R.string.stop; a.osc.target.endpoint == null -> R.string.start; else -> R.string.start_network }))
            }
            TextButton(onClick = a::closeCamera) { Text(stringResource(R.string.close)) }
        }
        Row(horizontalArrangement = gap) {
            FilledTonalButton(onClick = { focus.clearFocus(); manage = true }, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 6.dp), shape = RoundedCornerShape(13.dp),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface)) {
                Text(ui.model.label + "  ›", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
            }
            Choice(stringResource(R.string.lens_title), ui.lenses.getOrNull(ui.lensIndex) ?: stringResource(R.string.automatic),
                ui.lenses + stringResource(R.string.restore), ui.lenses.isNotEmpty(), a::selectLens)
        }
        Row(horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
            Choice(stringResource(R.string.point_title), stringResource(R.string.point_label, ui.points),
                stringArrayResource(R.array.point_modes).toList(), !ui.active) {
                if (!ui.active) a.setPoints(listOf(3, 5, 6)[it])
            }
            Choice(stringResource(R.string.smooth_title), stringResource(R.string.smoothing, a.profiles[ui.profile.ordinal]),
                a.profiles.toList()) { a.smooth(Smoothing.values()[it]) }
        }
        for (model in PoseModels.values()) {
            val state = a.models[model]
            if (state.busy || state.phase == Phase.FAILED) TextButton(onClick = { manage = true }) {
                Text(model.label + if (state.busy) " 正在下载 · 查看进度" else " 下载失败 · 查看详情")
            }
        }
        Row(horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
            Field(stringResource(R.string.height), ui.height, !ui.active, limit = 3) { ui.height = it }
            Box(Modifier.weight(2f)) { Note(stringResource(if (ui.active) R.string.switch_warning else R.string.privacy)) }
        }
        if (ui.approximate) Note(stringResource(R.string.estimated_focal))
    }
    if (manage) ModelDialog(a) { manage = false }
}

@Composable
private fun RowScope.Choice(title: String, value: String, options: List<String>, enabled: Boolean = true, choose: (Int) -> Unit) {
    var show by remember { mutableStateOf(false) }
    FilledTonalButton(onClick = { show = true }, enabled = enabled, modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(horizontal = 6.dp), shape = RoundedCornerShape(13.dp),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface)) {
        Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
    }
    if (show && enabled) AlertDialog(onDismissRequest = { show = false }, title = { Text(title) },
        text = { BlurDialogBackground(); Column(Modifier.verticalScroll(rememberScrollState())) {
            options.forEachIndexed { i, option -> TextButton(onClick = { show = false; choose(i) }) {
                Text(option, Modifier.fillMaxWidth())
            } }
        } }, confirmButton = { TextButton(onClick = { show = false }) { Text("取消") } })
}
