package io.pocketosc.ui.quest

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.pocketosc.R
import io.pocketosc.network.localEndpointOrNull
import io.pocketosc.quest.*
import io.pocketosc.ui.*

internal enum class AdbPicker { FIND, PAIR }

/** Pairing is phone-only. Neither the temporary endpoint nor the code participates in
 * saved instance state. Keep the dialog secure even while switching between its pages. */
@Composable
internal fun DevicePicker(monitor: QuestMonitor, initial: AdbPicker, close: () -> Unit, manualConnect: () -> Unit) {
    val setup = monitor.setup
    val discovery = setup.discovery
    var mode by remember { mutableStateOf(initial) }
    var selected by remember { mutableStateOf<AdbDevice?>(null) }
    var manual by remember { mutableStateOf(false) }
    DisposableEffect(setup) {
        setup.open()
        onDispose { setup.close() }
    }
    LaunchedEffect(monitor.running, setup.active) { if (monitor.running || !setup.active) close() }
    fun choose(device: AdbDevice) {
        if (device !in discovery.devices || setup.busy || monitor.running) return
        if (device.service == AdbService.PAIR) {
            selected = device
            mode = AdbPicker.PAIR
        } else {
            monitor.connect(device)
            close()
        }
    }
    val pairing = mode == AdbPicker.PAIR
    PocketSheet(stringResource(if (pairing) R.string.adb_pair else R.string.adb_find), close, secure = true) {
        if (setup.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Note(stringResource(if (setup.stage == PairStage.PAIRING) R.string.adb_pairing else R.string.adb_resolving))
            OutlinedButton(onClick = close, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_cancel)) }
            return@PocketSheet
        }
        if (setup.stage == PairStage.NEED_PORT) {
            var port by remember { mutableStateOf("") }
            Note(stringResource(R.string.adb_paired_help))
            Panel {
                Text(monitor.host)
                OutlinedTextField(port, { if (it.length <= 5 && it.all { c -> c in '0'..'9' }) port = it },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.adb_connect_port)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done))
                if (port.isNotEmpty() && !setup.canConnect(port)) Note(stringResource(R.string.adb_port_help), true)
            }
            PrimaryAction(stringResource(R.string.quest_start), enabled = setup.canConnect(port), icon = Glyph.Link) {
                setup.connect(port)
            }
            return@PocketSheet
        }
        Note(stringResource(if (pairing) R.string.adb_pair_help else R.string.adb_find_help))
        val devices = discovery.devices.filter { !pairing || it.service == AdbService.PAIR }
        val picked = if (manual || !pairing) null else selected ?: devices.singleOrNull()
        if (pairing && (picked != null || manual)) {
            if (picked != null && picked !in devices) {
                Note(stringResource(R.string.adb_lost), true)
            } else {
                key(picked, manual) { PairForm(monitor, picked) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CompactAction(stringResource(R.string.adb_find)) {
                    mode = AdbPicker.FIND; manual = false; selected = null
                }
                if (!manual) CompactAction(stringResource(R.string.adb_manual_pair)) { manual = true }
            }
            return@PocketSheet
        }
        if (devices.isNotEmpty()) Group {
            devices.sortedByDescending(monitor::known).forEachIndexed { index, device ->
                if (index > 0) RowDivider(true)
                val action = when {
                    device.service == AdbService.PAIR -> R.string.adb_pair
                    monitor.known(device) -> R.string.adb_known
                    device.service == AdbService.TLS -> R.string.adb_wireless
                    else -> R.string.adb_tcp
                }
                ActionRow(device.address, subtitle = stringResource(action),
                    icon = if (device.service == AdbService.PAIR) Glyph.Keyboard else Glyph.Link,
                    onClick = { choose(device) })
            }
        }
        when {
            discovery.failed -> Note(stringResource(R.string.target_failure), true)
            discovery.searching -> LinearProgressIndicator(Modifier.fillMaxWidth())
            devices.isEmpty() -> Note(stringResource(R.string.adb_none))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!pairing) CompactAction(stringResource(R.string.adb_pair)) { mode = AdbPicker.PAIR }
            CompactAction(stringResource(if (pairing) R.string.adb_manual_pair else R.string.adb_manual)) {
                if (pairing) manual = true else manualConnect()
            }
            if (!discovery.searching) CompactAction(stringResource(R.string.adb_refresh)) {
                discovery.stop(); discovery.start()
            }
        }
    }
}

@Composable
private fun PairForm(monitor: QuestMonitor, picked: AdbDevice?) {
    val setup = monitor.setup
    val focus = LocalFocusManager.current
    var host by remember { mutableStateOf(picked?.host ?: monitor.host) }
    var port by remember { mutableStateOf(picked?.port?.toString().orEmpty()) }
    var code by remember(host, port) { mutableStateOf("") }
    val target = localEndpointOrNull(host, port)
    val ready = target != null && validPairingCode(code)
    fun submit() {
        if (!ready || picked != null && picked !in setup.discovery.devices) return
        focus.clearFocus()
        setup.pair(target, code, picked?.network)
        code = ""
    }
    Panel {
        if (picked == null) {
            EndpointFields("IPv4", host, stringResource(R.string.adb_pair_port), port,
                changeHost = { host = it }, changePort = { port = it })
            if (port.isNotEmpty() && target == null) Note(stringResource(R.string.adb_bad_pair), true)
        } else Text(picked.address, style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(code, { input ->
            val digits = input.trim()
            if (digits.length <= 6 && digits.all { it in '0'..'9' }) code = digits
        }, label = { Text(stringResource(R.string.adb_code)) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.NumberPassword,
                imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { submit() }))
        when (setup.stage) {
            PairStage.REJECTED -> Note(stringResource(R.string.adb_rejected), true)
            PairStage.FAILED -> Note(stringResource(R.string.adb_failed), true)
            else -> Note(stringResource(R.string.adb_private))
        }
    }
    PrimaryAction(stringResource(R.string.adb_pair_connect), enabled = ready, icon = Glyph.Link, action = ::submit)
}
