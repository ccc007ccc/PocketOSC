package io.pocketosc.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.network.VRC_OSC_PORT

@Composable
internal fun TargetDialog(tools: PocketSession, network: NetworkAccess, close: () -> Unit) {
    val target = tools.osc.target
    val local = stringResource(R.string.target_local)
    fun label(value: OscTarget) = if (value.host == LOCAL_OSC_HOST) "$local · ${value.label}" else value.label
    val monitor = tools.monitor
    val discovery = tools.discovery
    var manual by rememberSaveable { mutableStateOf(!tools.osc.automatic) }
    var host by rememberSaveable { mutableStateOf(target.host) }
    var port by rememberSaveable { mutableStateOf(target.port.toString()) }
    val edited = remember(host, port) {
        try { OscTarget(host, port.toInt()) } catch (_: IllegalArgumentException) { null }
    }
    var changed by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { visible = false } }

    // A permission prompt can outlive this sheet or a target change from the browser.
    fun apply(requireLan: Boolean, select: () -> Boolean) {
        val automatic = tools.osc.automatic
        val action = {
            if (visible) {
                if (tools.osc.target == target && tools.osc.automatic == automatic && select()) close()
                else changed = true
            }
        }
        if (requireLan) network.request(notifications = false, action) else action()
    }
    PocketSheet(stringResource(R.string.osc_target), close) {
        if (tools.targetLocked) {
            Group {
                ActionRow(notice(label(target)), subtitle = notice(tools.targetLockHint), icon = Glyph.Target)
            }
            PrimaryAction(stringResource(R.string.action_done), action = close)
            return@PocketSheet
        }
        Note(stringResource(R.string.target_help))
        Segments(listOf(stringResource(R.string.target_auto), stringResource(R.string.target_manual)),
            if (manual) 1 else 0) { manual = it == 1; changed = false }
        if (changed) Note(stringResource(R.string.target_changed), true)
        if (manual) {
            Panel {
                EndpointFields(stringResource(R.string.host), host, "UDP", port,
                    changeHost = { host = it }, changePort = { port = it })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    if (monitor.host.isNotBlank()) CompactAction(stringResource(R.string.target_quest)) { host = monitor.host }
                    CompactAction(stringResource(R.string.target_local)) { host = LOCAL_OSC_HOST }
                    CompactAction(stringResource(R.string.target_disable)) { host = ""; port = VRC_OSC_PORT.toString() }
                }
                Note(stringResource(when {
                    port.toIntOrNull() !in 1..65535 -> R.string.target_bad_port
                    edited == null -> R.string.target_bad_host
                    host.isBlank() -> R.string.target_blank
                    edited.endpoint?.address?.isLoopbackAddress == true -> R.string.target_loop
                    else -> R.string.target_port
                }), error = edited == null)
            }
            PrimaryAction(stringResource(R.string.action_save), icon = Glyph.Check, enabled = edited != null) {
                if (edited != null) apply(edited.endpoint?.address?.isSiteLocalAddress == true) { tools.setTarget(edited) }
            }
        } else {
            val automatic = tools.osc.automatic
            Group {
                ActionRow(stringResource(R.string.target_prefer), icon = Glyph.Radio,
                    subtitle = if (automatic && target.endpoint != null) label(target) else stringResource(R.string.target_pref_detail),
                    onClick = { apply(true, tools::useAutomaticTarget) }) {
                    if (automatic) Symbol(Glyph.Check, tint = MaterialTheme.colorScheme.primary)
                }
                for (device in discovery.devices) {
                    RowDivider(true)
                    ActionRow(device.name, subtitle = label(device.target), icon = Glyph.Screen,
                        tint = Color(0xff3476c9), onClick = { apply(true) { tools.selectTarget(device) } }) {
                        if (target == device.target) Symbol(Glyph.Check, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            when {
                !tools.lanGranted -> PrimaryAction(stringResource(R.string.target_permission)) {
                    network.request(notifications = false) { if (visible) tools.refreshDiscovery() }
                }
                discovery.failed -> Note(stringResource(R.string.target_failure), true)
                discovery.searching -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Note(stringResource(R.string.target_scanning))
                }
                discovery.devices.isEmpty() -> Note(stringResource(R.string.target_none))
            }
        }
    }
}
