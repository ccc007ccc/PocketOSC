package io.pocketosc.ui.extensions

import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.MainActivity
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.extensions.*
import io.pocketosc.ui.*

@Composable
internal fun ExtensionCenter(tools: PocketSession, close: () -> Unit) {
    val activity = LocalActivity.current as MainActivity
    val network = networkAction(activity)
    val packages = tools.extensionPackages
    val routes = tools.extensionRoutes
    val editable = routes.editingAllowed && !packages.busy
    var section by rememberSaveable { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    val install = rememberLauncherForActivityResult(StartActivityForResult()) {
        packages.refresh(installerReturned = true)
    }
    val permission = rememberLauncherForActivityResult(StartActivityForResult()) {
        packages.confirm({}, { install.launch(it) }, permissionReturned = true)
    }
    val uninstall = rememberLauncherForActivityResult(StartActivityForResult()) {
        packages.refresh(uninstallerReturned = true)
    }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let { packages.prepare(uri = it) } }

    DisposableEffect(tools, section) {
        onDispose { tools.extensionHost.browse(false) }
    }
    LaunchedEffect(packages.notice) {
        if (packages.notice == InstallationNotice.INSTALLED) section = 0
    }
    LaunchedEffect(section, packages.pending, packages.notice, packages.busy) { list.scrollToItem(0) }

    PocketModal(close, ModalSize.CONTENT) { dismiss ->
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            GlyphTile(Glyph.Link, Color(0xff7963ce))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.extensions_center), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold)
                Note(stringResource(R.string.extensions_center_subtitle))
            }
            RoundButton(Glyph.Close, stringResource(R.string.action_close), onClick = dismiss)
        }
        Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Segments(listOf(stringResource(R.string.extensions_manage), stringResource(R.string.extensions_browse),
                stringResource(R.string.extensions_lan)), section) { section = it }
        }
        val records = tools.extensions.installed
        val catalog = rememberExtensionCatalog(tools.extensionIndexes)
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            item("installation") {
                InstallationState(packages, editable) {
                    packages.confirm({ permission.launch(it) }, { install.launch(it) })
                }
            }
            if (section == 1) {
                extensionCatalog(catalog, tools, editable && packages.pending == null)
            } else {
                val lan = section == 2
                val shown = records.filter { (it.source == ExtensionSource.LAN) == lan }
                item("actions") {
                    Group {
                        if (lan) {
                            ActionRow(stringResource(R.string.extensions_discover_lan), icon = Glyph.Web,
                                value = stringResource(when {
                                    tools.lanExtensionDiscovery.searching -> R.string.status_checking
                                    tools.lanExtensionDiscovery.failed -> R.string.extensions_status_unavailable
                                    else -> R.string.status_ready
                                }), onClick = { network.request(notifications = false) { tools.extensionHost.browse(true) } })
                        } else {
                            ActionRow(stringResource(R.string.extensions_import), icon = Glyph.Add,
                                subtitle = stringResource(R.string.extensions_import_help),
                                enabled = editable && packages.pending == null, onClick = {
                                    packages.launchSystem { picker.launch(arrayOf("*/*")) }
                                })
                        }
                        for (task in ExtensionTask.entries) {
                            val id = routes.route(task).extensionId ?: continue
                            val current = tools.extensions.find(id)
                            RowDivider(true)
                            ActionRow(stringResource(if (task == ExtensionTask.SPEECH) R.string.extensions_reset_speech
                                else R.string.extensions_reset_text), subtitle = current?.manifest?.name ?: id,
                                value = if (!tools.extensionHost.ready(id, task))
                                    stringResource(R.string.extensions_status_unavailable) else "",
                                enabled = editable, onClick = { routes.clear(task) })
                        }
                    }
                    if (lan) {
                        if (!tools.lanGranted) Note(stringResource(R.string.extensions_lan_permission))
                        Note(stringResource(R.string.extensions_lan_plaintext))
                    } else if (shown.isEmpty()) {
                        SectionTitle(stringResource(R.string.extensions_empty))
                        Note(stringResource(R.string.extensions_empty_help))
                    }
                }
                items(shown, key = { "record:" + it.routeId }) { record ->
                    ExtensionRow(record, tools, editable && packages.pending == null,
                        open = { activity.startActivity(it) }, remove = { uninstall.launch(it) })
                }
            }
        }
    }
}

@Composable
private fun InstallationState(packages: ExtensionInstallations, editable: Boolean, confirm: () -> Unit) {
    packages.notice?.let { notice ->
        val label = when (notice) {
            InstallationNotice.INSTALLED -> R.string.extensions_install_success
            InstallationNotice.REMOVED -> R.string.extensions_removed
            InstallationNotice.CANCELLED -> R.string.extensions_install_cancelled
            InstallationNotice.NOT_INSTALLED -> R.string.extensions_not_installed
            InstallationNotice.FAILED -> R.string.extensions_install_failed
            InstallationNotice.PERMISSION -> R.string.extensions_permission_needed
            InstallationNotice.NO_HANDLER -> R.string.extensions_no_handler
        }
        Note(stringResource(label), error = notice == InstallationNotice.FAILED || notice == InstallationNotice.NO_HANDLER)
    }
    if (packages.busy && packages.cancellable) {
        Group {
            ActionRow(stringResource(R.string.action_cancel), subtitle = stringResource(R.string.extensions_installing),
                onClick = packages::discard)
        }
    }
    val candidate = packages.pending ?: return
    Group {
        ExtensionDetails(candidate.manifest, candidate.record.identity?.signerSha256)
        Note(stringResource(R.string.extensions_catalog_warning))
        ActionRow(stringResource(R.string.extensions_confirm), icon = Glyph.Download, enabled = editable, onClick = confirm)
        ActionRow(stringResource(R.string.action_cancel), enabled = !packages.busy, onClick = packages::discard)
    }
}

@Composable
private fun ExtensionRow(record: ExtensionRecord, tools: PocketSession, editable: Boolean,
                         open: (Intent) -> Unit, remove: (Intent) -> Unit) {
    val packages = tools.extensionPackages
    val routes = tools.extensionRoutes
    val lan = record.source == ExtensionSource.LAN
    val present = lan || packages.available(record)
    val status = when {
        !present || record.status == ExtensionStatus.UNAVAILABLE -> R.string.extensions_status_unavailable
        record.status == ExtensionStatus.ERROR -> R.string.extensions_status_error
        record.status == ExtensionStatus.DISABLED -> R.string.extensions_status_disabled
        lan -> R.string.extensions_status_available
        else -> R.string.extensions_status_installed
    }
    var details by rememberSaveable(record.routeId) { mutableStateOf(false) }
    Group {
        ActionRow(record.manifest.name, subtitle = extensionSummary(record.manifest), value = stringResource(status),
            icon = Glyph.Link, onClick = { details = !details })
        if (details) ExtensionDetails(record.manifest, record.identity?.signerSha256)
        record.endpoint?.let { Note(it) }
        for (task in ExtensionTask.entries) {
            val speech = task == ExtensionTask.SPEECH
            val capability = if (speech) ExtensionCapability.SPEECH_RECOGNITION else ExtensionCapability.TRANSLATION
            if (capability !in record.manifest.capabilities) continue
            val selected = routes.route(task).extensionId == record.routeId
            ActionRow(stringResource(if (speech) R.string.extensions_use_speech else R.string.extensions_use_translation),
                value = stringResource(if (selected) R.string.extensions_selected else R.string.extensions_not_selected),
                icon = if (speech) Glyph.Voice else Glyph.Translate,
                enabled = editable && tools.extensionHost.ready(record.routeId, task),
                onClick = { routes.select(task, record.routeId) })
        }
        if (!lan) {
            if (present) {
                ActionRow(stringResource(R.string.extensions_open), subtitle = stringResource(R.string.extensions_open_help),
                    enabled = editable, onClick = { packages.open(record, open) })
                ActionRow(stringResource(if (record.status == ExtensionStatus.DISABLED) R.string.extensions_enable
                    else R.string.extensions_disable), enabled = editable, onClick = { packages.toggle(record) })
            }
            ActionRow(stringResource(if (present) R.string.extensions_remove else R.string.extensions_forget),
                icon = Glyph.Close, tint = MaterialTheme.colorScheme.error,
                enabled = editable, onClick = { packages.remove(record, remove) })
        }
    }
}

@Composable
internal fun extensionSummary(manifest: ExtensionManifest): String {
    val capabilities = manifest.capabilities.map {
        stringResource(if (it == ExtensionCapability.SPEECH_RECOGNITION) R.string.extensions_speech
            else R.string.extensions_translation)
    }
    val runtimes = manifest.runtimes.map {
        stringResource(when (it) {
            ExtensionRuntime.OFFLINE -> R.string.extensions_runtime_offline
            ExtensionRuntime.CLOUD -> R.string.extensions_runtime_cloud
            ExtensionRuntime.LAN -> R.string.extensions_lan
        })
    }
    return (listOf(manifest.version) + capabilities + runtimes).joinToString(" · ")
}

@Composable
internal fun ExtensionDetails(manifest: ExtensionManifest, signer: String?) {
    val metadata = listOf(manifest.author, manifest.license, manifest.sourceUrl).filter(String::isNotBlank)
    SectionTitle(manifest.name)
    Note(extensionSummary(manifest))
    if (manifest.description.isNotBlank()) Note(manifest.description)
    if (metadata.isNotEmpty()) Note(metadata.joinToString(" · "))
    if (manifest.languages.isNotEmpty()) Note(manifest.languages.joinToString())
    if (manifest.minAppVersion.isNotBlank()) Note(stringResource(R.string.extensions_minimum, manifest.minAppVersion))
    if (signer != null) {
        Note(manifest.packageName)
        Note(stringResource(R.string.extensions_signer) + "\n" + signer)
    }
}
