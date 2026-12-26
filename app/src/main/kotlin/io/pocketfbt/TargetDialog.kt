package io.pocketfbt

import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun TargetDialog(activity: MainActivity, open: Boolean, close: () -> Unit) {
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = open
    if (!visible.currentState && !open && visible.isIdle) return
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        AnimatedVisibility(visibleState = visible,
            enter = fadeIn(tween(175)) + scaleIn(tween(220), initialScale = .94f) + slideInVertically(tween(210)) { it / 18 },
            exit = fadeOut(tween(115)) + scaleOut(tween(130), targetScale = .97f)) {
            TargetCard(activity, close)
        }
    }
}

@Composable
private fun TargetCard(activity: MainActivity, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val target = activity.osc.target
    val monitor = activity.monitor
    val locked = activity.ui.active || activity.chat.locked
    var host by rememberSaveable(target.host, target.port) { mutableStateOf(target.host) }
    var port by rememberSaveable(target.host, target.port) { mutableStateOf(target.port.toString()) }
    val edited = remember(host, port) {
        try { OscTarget(host, port.toInt()) } catch (_: IllegalArgumentException) { null }
    }
    Surface(Modifier.widthIn(max = 444.dp).fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
        shape = RoundedCornerShape(26.dp), color = colors.surface, contentColor = colors.onSurface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Canvas(Modifier.size(42.dp).background(colors.primaryContainer, RoundedCornerShape(14.dp)).padding(9.dp)) {
                    drawCircle(colors.primary, radius = size.width * .09f)
                    for (radius in listOf(.26f, .45f)) {
                        val r = size.width * radius
                        for (angle in listOf(-45f, 135f)) drawArc(colors.primary, angle, 90f, false,
                            center - Offset(r, r), Size(r * 2, r * 2), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                    }
                }
                Column {
                    Text("OSC 目标", fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
                    Note("聊天框和身体追踪共用此地址")
                }
            }
            if (locked) {
                Text(target.label, fontWeight = FontWeight.SemiBold, color = colors.primary)
                Note("请先停止追踪和广播，再更改目标。")
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Field(stringResource(R.string.host), host, true, ip = true, hint = "仅本机") { host = it }
                    Field("UDP", port, true) { port = it }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { host = monitor.host }, enabled = monitor.host.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 14.dp)) { Text("使用头显 IP") }
                    TextButton(onClick = { host = "" }) { Text("仅本机") }
                }
                val help = when {
                    port.toIntOrNull() !in 1..65535 -> "UDP 端口应在 1 到 65535 之间。"
                    edited == null -> "请填写有效的局域网 IPv4 地址。"
                    host.isBlank() -> "只在手机上追踪，不向游戏发送 OSC 消息。"
                    else -> "在 VRChat 中开启 OSC，默认接收端口为 9000。"
                }
                Box(Modifier.fillMaxWidth().animateContentSize().background(
                    if (edited == null) colors.errorContainer else colors.surfaceContainerLow, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Note(help, error = edited == null)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically) {
                if (!locked) TextButton(onClick = close) { Text("取消") }
                Button(enabled = locked || edited != null, onClick = {
                    if (locked || (edited != null && activity.setOscTarget(edited))) close()
                }) { Text(if (locked) "知道了" else "保存") }
            }
        }
    }
}
