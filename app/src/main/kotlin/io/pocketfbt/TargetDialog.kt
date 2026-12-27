package io.pocketfbt

import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun TargetDialog(activity: MainActivity, open: Boolean, network: NetworkAccess, close: () -> Unit) {
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = open
    if (!visible.currentState && !open && visible.isIdle) return
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BlurDialogBackground()
        AnimatedVisibility(visibleState = visible,
            enter = fadeIn(tween(175)) + scaleIn(tween(220), initialScale = .94f) + slideInVertically(tween(210)) { it / 18 },
            exit = fadeOut(tween(115)) + scaleOut(tween(130), targetScale = .97f)) {
            TargetCard(activity, network, close)
        }
    }
}

@Composable
private fun TargetCard(activity: MainActivity, network: NetworkAccess, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tools = activity.tools
    val target = activity.osc.target
    val monitor = activity.monitor
    val locked = tools.targetLocked
    var draftHost by rememberSaveable { mutableStateOf<String?>(null) }
    var draftPort by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedName by rememberSaveable { mutableStateOf<String?>(null) }
    val host = draftHost ?: target.host
    val port = draftPort ?: target.port.toString()
    val edited = remember(host, port) {
        try { OscTarget(host, port.toInt()) } catch (_: IllegalArgumentException) { null }
    }
    val selected = tools.discovery.devices.find { it.name == selectedName && it.target == edited }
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
                Note(tools.targetLockHint)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Field(stringResource(R.string.host), host, true, ip = true, hint = "局域网 IPv4") {
                        draftHost = it; draftPort = port; selectedName = null
                    }
                    Field("UDP", port, true) { draftHost = host; draftPort = it; selectedName = null }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { draftHost = monitor.host; draftPort = port; selectedName = null },
                        enabled = monitor.host.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 14.dp)) { Text("使用头显 IP") }
                    TextButton(onClick = { draftHost = LOCAL_OSC_HOST; draftPort = port; selectedName = null }) {
                        Text("仅本机")
                    }
                    TextButton(onClick = { draftHost = ""; draftPort = port; selectedName = null },
                        contentPadding = PaddingValues(horizontal = 6.dp)) { Text("不发送 OSC") }
                }
                val help = when {
                    port.toIntOrNull() !in 1..65535 -> "UDP 端口应在 1 到 65535 之间。"
                    edited == null -> "请填写有效的局域网 IPv4 地址。"
                    host.isBlank() -> "只在手机上校准和预览，暂停 OSC 输出。"
                    edited.endpoint?.address?.isLoopbackAddress == true -> "OSC 只发送到这部手机。"
                    else -> "在 VRChat 中开启 OSC，默认接收端口为 9000。"
                }
                Box(Modifier.fillMaxWidth().heightIn(min = 58.dp).background(
                    if (edited == null) colors.errorContainer else colors.surfaceContainerLow, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Note(help, error = edited == null)
                }
                HorizontalDivider()
                Text("发现 VRChat 设备", fontWeight = FontWeight.SemiBold)
                Note(when {
                    !tools.lanGranted -> "允许局域网访问后可发现 VRChat。"
                    tools.discovery.searching -> "正在搜索同一局域网内的 VRChat…"
                    tools.discovery.failed -> "暂时无法搜索，仍可手动填写地址。"
                    tools.discovery.devices.isEmpty() -> "未发现设备。确认两台设备在同一网络，且 VRChat 已开启 OSC。"
                    tools.discovery.devices.size == 1 -> tools.discovery.devices.single().let { "已发现 "+it.name+" · "+it.target.label }
                    else -> "点选设备后保存。自动选择会优先使用上次的设备。"
                })
                if (tools.discovery.devices.size > 1) Column(Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (device in tools.discovery.devices) {
                        val current = device == selected || draftHost == null && device.target == target
                        CompactChoice(current, Modifier.fillMaxWidth(), alignment = Alignment.CenterStart, onClick = {
                            draftHost = device.target.host
                            draftPort = device.target.port.toString()
                            selectedName = device.name
                        }) {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                Text(device.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(device.target.label)
                            }
                        }
                    }
                }
                TextButton(onClick = {
                    network.request(notifications = false) {
                        if (tools.useAutomaticTarget()) {
                            draftHost = null; draftPort = null; selectedName = null
                        }
                    }
                }) { Text(if (tools.osc.automatic && draftHost == null) "自动选择已开启" else "使用自动选择") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically) {
                if (!locked) TextButton(onClick = close) { Text("取消") }
                Button(enabled = locked || edited != null && (selectedName == null || selected != null), onClick = {
                    if (locked || draftHost == null || selected?.let(tools::selectTarget) == true ||
                        selectedName == null && edited != null && activity.setOscTarget(edited)) close()
                }) { Text(if (locked) "知道了" else "保存") }
            }
        }
    }
}
