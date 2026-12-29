package io.pocketosc.ui.models

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.pocketosc.MainActivity
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.network.pastedEndpoint
import io.pocketosc.sharing.*
import io.pocketosc.ui.*

@Composable
internal fun SharingRow(tools: PocketSession, open: () -> Unit) {
    val sharing = tools.sharing
    val subtitle = when {
        sharing.hosting != null -> stringResource(R.string.sharing_count, sharing.connections)
        sharing.joining -> stringResource(R.string.sharing_connecting)
        sharing.client != null -> sharing.address
        tools.routes.shared -> stringResource(R.string.sharing_lost)
        else -> stringResource(R.string.sharing_entry)
    }
    ActionRow(stringResource(R.string.sharing_title), subtitle = subtitle, icon = Glyph.Radio, onClick = open)
}

@Composable
internal fun SharedModels(tools: PocketSession, close: () -> Unit) {
    val activity = LocalActivity.current as MainActivity
    val network = networkAction(activity)
    val sharing = tools.sharing
    val routes = tools.routes
    var hostTab by remember { mutableStateOf(sharing.hosting != null) }
    var address by remember { mutableStateOf("") }
    val subscription = sharing.discovery
    val scan = !hostTab && !sharing.active && tools.lanGranted
    DisposableEffect(scan, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START && scan) subscription.start()
            if (event == Lifecycle.Event.ON_STOP) subscription.stop()
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            subscription.stop()
        }
    }
    fun changed() = Toast.makeText(activity, R.string.models_changed, Toast.LENGTH_SHORT).show()
    PocketSheet(stringResource(R.string.sharing_title), close) {
        val host = sharing.hosting
        val guest = sharing.client?.peer
        if (!sharing.active) {
            Segments(listOf(stringResource(R.string.sharing_search), stringResource(R.string.sharing_host)),
                if (hostTab) 1 else 0) { hostTab = it == 1 }
            sharing.problem?.let { problem ->
                Note(stringResource(when (problem) {
                    ShareProblem.CONNECT -> R.string.sharing_failed
                    ShareProblem.NETWORK -> R.string.sharing_network
                    ShareProblem.LOST -> R.string.sharing_lost
                }), error = true)
            }
            if (routes.shared) {
                if (sharing.problem == null) Note(stringResource(R.string.sharing_lost), error = true)
                TextButton(enabled = routes.editable, onClick = { if (routes.editable) routes.clear() }) {
                    Text(stringResource(R.string.models_switch_local))
                }
            }
        }
        when {
            host != null -> {
                Panel {
                    StatusPill(when {
                        sharing.address.isBlank() -> stringResource(R.string.sharing_starting)
                        sharing.connections == 0 -> stringResource(R.string.sharing_wait)
                        else -> stringResource(R.string.sharing_count, sharing.connections)
                    })
                    if (sharing.address.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else {
                        sharing.advertised?.takeIf(String::isNotEmpty)?.let { Text(it, fontWeight = FontWeight.Bold) }
                        Text(sharing.address, style = MaterialTheme.typography.titleMedium)
                        if (sharing.advertised == "") Note(stringResource(R.string.sharing_manual_only))
                    }
                    Note(stringResource(R.string.sharing_open))
                }
                OfferedModels(host)
                PrimaryAction(stringResource(R.string.sharing_stop), stop = true) { sharing.stop() }
            }
            guest != null -> {
                StatusPill(guest.address)
                var speech by remember(guest) { mutableStateOf(guest.offer.available(true)) }
                var text by remember(guest) { mutableStateOf(guest.offer.available(false)) }
                Note(stringResource(R.string.sharing_ready))
                Group {
                    for (asr in listOf(true, false)) {
                        if (!guest.offer.available(asr)) continue
                        if (!asr && guest.offer.available(true)) RowDivider()
                        val used = routes.peer(asr) === guest
                        ToggleRow(stringResource(if (asr) R.string.warm_asr else R.string.warm_mt),
                            if (asr) speech else text, guest.offer.label(asr) +
                                if (used) " · " + stringResource(R.string.sharing_using) else "",
                            enabled = routes.editable && !used) { if (asr) speech = it else text = it }
                    }
                }
                if (!speech || !text) {
                    Note(stringResource(R.string.sharing_not_selected))
                    if (!speech) Note(stringResource(R.string.warm_asr) + " · " + taskLabel(tools, true))
                    if (!text) Note(stringResource(R.string.warm_mt) + " · " + taskLabel(tools, false))
                }
                Note(stringResource(R.string.sharing_privacy))
                if (!routes.editable) Note(stringResource(R.string.sharing_busy))
                val apply = speech && routes.peer(true) !== guest || text && routes.peer(false) !== guest
                if (apply) PrimaryAction(stringResource(R.string.sharing_apply), enabled = routes.editable) {
                    if (tools.useSharedModels(guest, speech, text)) close() else changed()
                }
                OutlinedButton(onClick = { sharing.stop() }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.sharing_disconnect))
                }
            }
            sharing.joining -> {
                StatusPill(sharing.address)
                Note(stringResource(R.string.sharing_connecting))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                PrimaryAction(stringResource(R.string.action_cancel), stop = true) { sharing.stop() }
            }
            hostTab -> {
                val offer = tools.shareable
                Note(stringResource(R.string.sharing_host_help))
                if (offer == null) Note(stringResource(R.string.sharing_need))
                else {
                    OfferedModels(offer)
                    if (!routes.editable) Note(stringResource(R.string.sharing_busy))
                    PrimaryAction(stringResource(R.string.sharing_start), icon = Glyph.Radio,
                        enabled = routes.editable && !routes.shared) {
                        network {
                            if (!tools.shareModels(offer) && sharing.problem == null) changed()
                        }
                    }
                }
            }
            else -> {
                Note(stringResource(R.string.sharing_scan))
                when {
                    !tools.lanGranted -> PrimaryAction(stringResource(R.string.target_permission)) {
                        network.request(false) { if (!sharing.active) subscription.start() }
                    }
                    subscription.devices.isNotEmpty() -> Group {
                        subscription.devices.forEachIndexed { index, device ->
                            if (index > 0) RowDivider(true)
                            ActionRow(device.name, subtitle = device.address, icon = Glyph.Radio,
                                onClick = { network { sharing.join(device) } })
                        }
                    }
                    subscription.searching -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> Note(stringResource(R.string.sharing_empty))
                }
                SectionTitle(stringResource(R.string.sharing_manual))
                OutlinedTextField(address, { address = it.take(32) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.sharing_address)) },
                    placeholder = { Text("192.168.1.10:45678") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
                PrimaryAction(stringResource(R.string.sharing_connect), enabled = pastedEndpoint(address.trim()) != null) {
                    val shown = address
                    network { sharing.joinManual(shown) }
                }
            }
        }
    }
}

@Composable
private fun OfferedModels(offer: ModelOffer) {
    Group {
        if (offer.speech.isNotBlank()) ActionRow(stringResource(R.string.warm_asr), subtitle = offer.speech, icon = Glyph.Mic)
        if (offer.text.isNotBlank()) {
            if (offer.speech.isNotBlank()) RowDivider(true)
            ActionRow(stringResource(R.string.warm_mt), subtitle = offer.text, icon = Glyph.Translate)
        }
    }
}

@Composable
internal fun SharingApproval(check: PairCheck) {
    val reject = { check.decide(false) }
    PocketModal(reject, ModalSize.ALERT, secure = true) {
        AlertContent(confirmButton = {
            TextButton(onClick = { check.decide(true) }) { Text(stringResource(R.string.sharing_confirm)) }
        }, dismissButton = {
            TextButton(onClick = reject) { Text(stringResource(R.string.action_cancel)) }
        }, title = { Text(stringResource(R.string.sharing_check)) }) {
            Text(check.address, style = MaterialTheme.typography.bodyMedium)
            Text(check.digits.chunked(3).joinToString(" "), fontSize = 32.sp, letterSpacing = 3.sp,
                fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Note(stringResource(if (check.hosting) R.string.sharing_check_host else R.string.sharing_check_guest))
        }
    }
}
