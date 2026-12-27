package io.pocketfbt

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun MonitorPage(tools: PocketSession, wide: Boolean, openTarget: () -> Unit, network: NetworkAccess) {
    val m = tools.monitor
    val inset = LocalToolHeaderInset.current
    val scroll = Modifier.verticalScroll(rememberScrollState()).padding(top = inset, bottom = 16.dp)
    val spacing = Arrangement.spacedBy(12.dp)
    if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = spacing) {
        Column(Modifier.weight(1f).then(scroll), verticalArrangement = spacing) {
            DevicePanel(m)
            ConnectPanel(m, tools.osc.target.host, network)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = inset, bottom = 16.dp)) {
            ChatPanel(tools, openTarget, network)
        }
    } else Column(Modifier.fillMaxSize().then(scroll), verticalArrangement = spacing) {
        DevicePanel(m)
        ConnectPanel(m, tools.osc.target.host, network)
        ChatPanel(tools, openTarget, network)
    }
}

@Composable
private fun DevicePanel(m: QuestMonitor) {
    val sample = m.reading
    val device = sample?.hardware
    Column(Modifier.fillMaxWidth().background(Color(0xff102e31), RoundedCornerShape(22.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(device?.model ?: "Meta Quest", Modifier.weight(1f), color = Color.White,
                fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(when {
                m.retry > 0 -> "重连中…"
                device != null -> "每秒更新"
                m.running -> "连接中…"
                else -> "等待连接"
            }, color = Color(0xff82edd0), fontSize = 12.sp)
        }
        val details = listOfNotNull(device?.chips, device?.cores?.let { "$it 核" },
            device?.android?.takeIf { it.isNotBlank() }?.let { "Android $it" }).filter(String::isNotBlank)
        Text(details.joinToString(" · ").ifBlank { "连接头显后显示机型和硬件配置" },
            fontSize = 12.sp, lineHeight = 17.sp, color = Color(0xffbbd7d4))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            Gauge("CPU", sample?.cpu, Color(0xff6bf0ca))
            Gauge("GPU", sample?.gpu, Color(0xff99c6ff))
            Gauge("内存", sample?.ram, Color(0xffffc797))
        }
        if (sample != null) Text(listOfNotNull(sample.memory.takeIf { it.isNotBlank() }?.let { "内存  $it" },
            if (sample.gpu == null) "GPU 暂不可读" else null).joinToString("  ·  "),
            fontSize = 12.sp, color = Color(0xffbbd7d4))
    }
}

@Composable
private fun Gauge(label: String, value: Int?, tint: Color) {
    val progress by animateFloatAsState((value ?: 0) / 100f, tween(420), label = label)
    Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(5.dp)) {
            val stroke = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Color(0xff305154), 140f, 260f, false, style = stroke)
            if (progress > 0) drawArc(tint, 140f, 260f * progress, false, style = stroke)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 10.dp)) {
            Text(usage(value), fontWeight = FontWeight.Bold, color = Color.White, fontSize = 19.sp, lineHeight = 23.sp)
            Text(label, color = tint, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
private fun ConnectPanel(m: QuestMonitor, oscHost: String, network: NetworkAccess) {
    val focus = LocalFocusManager.current
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("无线 ADB", fontWeight = FontWeight.SemiBold)
                if (m.running) Note("${m.host}:${m.port}")
            }
            Button(onClick = {
                focus.clearFocus()
                if (m.running) m.stop() else network(m::start)
            }) { Text(if (m.reading != null) "断开" else if (m.running) "取消" else "连接头显") }
        }
        Disclosure(!m.running) {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("Quest IPv4", m.host, !m.running, ip = true) { m.host = it; m.error = "" }
                    Field(stringResource(R.string.port), m.port, !m.running) { m.port = it; m.error = "" }
                }
                if (oscHost.isNotEmpty()) TextButton(onClick = {
                    if (!m.running) { m.host = oscHost; m.error = ""; m.save() }
                    focus.clearFocus()
                }, enabled = m.host != oscHost) { Text("填入 OSC IP") }
            }
        }
        when {
            m.error.isNotEmpty() -> Note(m.error, error = true)
            !m.running -> Unit
            m.retry > 0 -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Note("连接中断，正在重连（${m.retry}/3）。监控广播已停止，重连后需手动开启。")
            }
            m.reading == null -> { LinearProgressIndicator(Modifier.fillMaxWidth()); Note("请在头显内允许 USB 调试，等待连接。") }
            !m.ready -> Note("正在计算 CPU 占用…")
            else -> Note("切换应用后继续监控。锁屏时请允许后台活动。")
        }
        BackgroundHelp(adb = !m.running)
    }
}

@Composable
internal fun BackgroundHelp(adb: Boolean = false) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(horizontal = 2.dp)) {
        Text(when {
            expanded -> "收起说明  ▴"
            adb -> "连接说明和后台设置  ▾"
            else -> "锁屏掉线或看不到通知？  ▾"
        }, fontSize = 13.sp)
    }
    Disclosure(expanded) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (adb) Note("请在可信 Wi-Fi 上开启头显的网络 ADB。首次连接需在头显内授权。")
            val colorOs = Build.MANUFACTURER.lowercase() in setOf("oneplus", "oppo", "realme")
            Note(if (colorOs) "在应用设置中打开「耗电管理」，选择「完全允许后台行为」。如果系统没有此项，请允许后台活动。"
                 else "在应用设置中打开电池或耗电管理，允许 PocketOSC 在后台运行。")
            Note("后台运行会增加耗电。允许通知后可在通知栏停止广播或结束全部任务。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ("package:" + context.packageName).toUri())
                val notifications = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                OutlinedButton(onClick = { context.startActivity(details) }) { Text("应用设置") }
                OutlinedButton(onClick = { context.startActivity(notifications) }) { Text("通知设置") }
            }
        }
    }
}
