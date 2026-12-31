package io.pocketosc.ui.quest

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pocketosc.AppSettings
import io.pocketosc.DeviceProfile
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.quest.QuestMonitor
import io.pocketosc.quest.usage
import io.pocketosc.ui.CompactAction
import io.pocketosc.ui.Disclosure
import io.pocketosc.ui.EndpointFields
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.GlyphTile
import io.pocketosc.ui.Group
import io.pocketosc.ui.LocalNight
import io.pocketosc.ui.LocalDevice
import io.pocketosc.ui.LocalToolBottomInset
import io.pocketosc.ui.LocalToolHeaderInset
import io.pocketosc.ui.NetworkAccess
import io.pocketosc.ui.Note
import io.pocketosc.ui.Panel
import io.pocketosc.ui.PrimaryAction
import io.pocketosc.ui.Segments
import io.pocketosc.ui.StatusNote
import io.pocketosc.ui.StatusPill
import io.pocketosc.ui.Symbol
import io.pocketosc.ui.ToolColumn

@Composable
internal fun MonitorPage(tools: PocketSession, wide: Boolean, openTarget: () -> Unit, network: NetworkAccess) {
    val monitor = tools.monitor
    val focus = LocalFocusManager.current
    var template by rememberSaveable { mutableStateOf(false) }
    val locked = tools.chat.publishing && tools.chat.input.telemetry
    val connection: @Composable () -> Unit = {
        DevicePanel(monitor)
        HeartPanel(tools.heart)
        ConnectPanel(monitor, tools.osc.target.host, network)
    }
    val broadcast: @Composable () -> Unit = {
        BroadcastEditor(tools, openTarget, network, if (wide) null else ({ template = false }))
    }
    if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ToolColumn(Modifier.weight(1f)) { connection() }
        ToolColumn(Modifier.weight(1f)) {
            broadcast()
        }
    } else {
        Column(Modifier.fillMaxSize().padding(top = LocalToolHeaderInset.current + 5.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Segments(listOf(stringResource(R.string.quest_device),
                stringResource(if (locked) R.string.status_broadcast else R.string.quest_template)),
                if (template) 1 else 0) { focus.clearFocus(); template = it == 1 }
            key(template) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())
                    .padding(bottom = LocalToolBottomInset.current + 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (template) broadcast() else connection()
                }
            }
        }
    }
}

@Composable
private fun DevicePanel(m: QuestMonitor) {
    val sample = m.reading
    val device = sample?.hardware
    val colors = MaterialTheme.colorScheme
    Group {
        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(
            colors.primaryContainer.copy(alpha = .60f), colors.surface))).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Symbol(Glyph.Monitor, size = 28.dp, tint = colors.primary)
                Text(device?.model ?: stringResource(R.string.quest_idle), Modifier.weight(1f), fontSize = 18.sp,
                    lineHeight = 22.sp, fontWeight = FontWeight.Bold)
                if (m.running) StatusPill(stringResource(when {
                    m.retry > 0 -> R.string.quest_retry
                    device != null -> R.string.quest_live
                    else -> R.string.quest_pending
                }), active = device != null)
            }
            val details = listOfNotNull(device?.chips, device?.cores?.let { stringResource(R.string.quest_cores, it) },
                device?.android?.takeIf { it.isNotBlank() }?.let { "Android $it" }).filter(String::isNotBlank)
            Note(if (details.isEmpty()) stringResource(R.string.quest_hw) else details.joinToString(" · "))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Gauge("CPU", sample?.cpu, colors.primary)
                Gauge("GPU", sample?.gpu, colors.tertiary)
                Gauge("RAM", sample?.ram, if (LocalNight.current) Color(0xffffc797) else Color(0xffb75c00))
            }
            if (sample != null) {
                val info = listOfNotNull(sample.memory.ifBlank { null },
                    if (sample.gpu == null) stringResource(R.string.quest_gpu) else null)
                if (info.isNotEmpty()) Note(info.joinToString("  ·  "))
            }
        }
    }
}

@Composable
private fun RowScope.Gauge(label: String, value: Int?, tint: Color) {
    val progress by animateFloatAsState((value ?: 0) / 100f, tween(420), label = label)
    Box(Modifier.weight(1f).semantics(mergeDescendants = true) { }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.widthIn(max = 112.dp).aspectRatio(1f).padding(5.dp)) {
            val stroke = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
            drawArc(tint.copy(alpha = .13f), 140f, 260f, false, style = stroke)
            if (progress > 0) drawArc(tint, 140f, 260f * progress, false, style = stroke)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 8.dp)) {
            Text(usage(value), fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 20.sp)
            Text(label, color = tint, fontSize = 11.5.sp, lineHeight = 15.sp)
        }
    }
}

@Composable
private fun ConnectPanel(m: QuestMonitor, oscHost: String, network: NetworkAccess) {
    val focus = LocalFocusManager.current
    var picker by remember { mutableStateOf<AdbPicker?>(null) }
    var manual by rememberSaveable { mutableStateOf(m.host.isNotBlank()) }
    var visible by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { visible = false } }
    fun open(mode: AdbPicker) {
        focus.clearFocus()
        network { if (visible && !m.running) picker = mode }
    }
    picker?.let { mode ->
        DevicePicker(m, mode, { picker = null }, { manual = true; picker = null })
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlyphTile(Glyph.Radio, Color(0xff316fc7))
            Text(stringResource(R.string.quest_adb), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            if (m.running) Note("${m.host}:${m.port}")
        }
        if (!m.running) {
            Note(stringResource(R.string.quest_hint))
            if (!manual && m.host.isBlank()) {
                PrimaryAction(stringResource(R.string.adb_find), icon = Glyph.Radio) { open(AdbPicker.FIND) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (manual || m.host.isNotBlank()) CompactAction(stringResource(R.string.adb_find)) { open(AdbPicker.FIND) }
                CompactAction(stringResource(R.string.adb_pair)) { open(AdbPicker.PAIR) }
                if (!manual && m.host.isBlank()) CompactAction(stringResource(R.string.adb_manual)) { manual = true }
            }
            if (manual || m.host.isNotBlank()) {
                EndpointFields(stringResource(R.string.quest_ip), m.host, stringResource(R.string.port), m.port,
                    changeHost = { manual = true; m.editAddress(host = it) }, changePort = { m.editAddress(port = it) })
                if (m.port.isEmpty()) Note(stringResource(R.string.adb_port_help))
                if (oscHost.isNotEmpty() && m.host != oscHost) CompactAction(stringResource(R.string.quest_fill)) {
                    if (!m.running) { m.editAddress(host = oscHost); m.save() }
                    focus.clearFocus()
                }
            }
        }
        when {
            m.error.isNotEmpty() -> StatusNote(m.error, error = true)
            !m.running -> Unit
            m.retry > 0 -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Note(stringResource(R.string.quest_interrupted, m.retry))
            }
            m.reading == null -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Note(stringResource(if (m.encrypted) R.string.adb_connecting else R.string.quest_allow))
            }
            !m.ready -> Note(stringResource(R.string.quest_sampling))
            else -> Note((if (m.encrypted) "TLS · " else "") + stringResource(R.string.quest_background))
        }
        val host = m.host
        val port = m.port
        if (m.running || manual || m.host.isNotBlank()) PrimaryAction(stringResource(when {
            m.reading != null -> R.string.quest_stop
            m.running -> R.string.action_cancel
            else -> R.string.quest_start
        }), stop = m.running, icon = if (m.running) Glyph.Stop else Glyph.Link) {
            focus.clearFocus()
            if (m.running) m.stop() else network { if (visible && m.host == host && m.port == port) m.start() }
        }
    }
    BackgroundHelp(adb = !m.running)
}

@Composable
internal fun BackgroundHelp(adb: Boolean = false) {
    val context = LocalContext.current
    val device = LocalDevice.current
    val quest = device == DeviceProfile.QUEST
    var expanded by rememberSaveable { mutableStateOf(quest && !adb) }
    val colors = MaterialTheme.colorScheme
    Group {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
            .heightIn(min = if (device.headset) 62.dp else 52.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol(Glyph.Info, size = 19.dp, tint = colors.primary)
            Text(stringResource(when {
                quest && !adb -> R.string.bg_quest_title
                device == DeviceProfile.PICO && !adb -> R.string.bg_pico_title
                expanded -> R.string.bg_close
                adb -> R.string.quest_help
                else -> R.string.bg_help
            }), Modifier.weight(1f), fontSize = 13.sp, color = colors.primary)
            Symbol(Glyph.Down, Modifier.graphicsLayer { rotationZ = if (expanded) 180f else 0f },
                size = 14.dp, tint = colors.onSurfaceVariant)
        }
        Disclosure(expanded) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (adb) {
                    Note(stringResource(R.string.quest_network))
                    Note(stringResource(R.string.quest_gpu_help))
                }
                if (quest) {
                    Note(stringResource(R.string.bg_quest_steps))
                    Note(stringResource(R.string.bg_quest_permissions))
                } else if (device == DeviceProfile.PICO) {
                    Note(stringResource(R.string.bg_pico_steps))
                    Note(stringResource(R.string.bg_pico_permissions))
                } else {
                    val colorOs = Build.MANUFACTURER.lowercase() in setOf("oneplus", "oppo", "realme")
                    Note(stringResource(if (colorOs) R.string.bg_coloros else R.string.bg_allow))
                    Note(stringResource(R.string.bg_battery))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { AppSettings.show(context, device) }) {
                        Text(stringResource(if (quest) R.string.bg_android_settings else R.string.open_settings))
                    }
                    TextButton(onClick = { AppSettings.show(context, device, notifications = true) }) {
                        Text(stringResource(R.string.bg_notifications))
                    }
                }
            }
        }
    }
}
