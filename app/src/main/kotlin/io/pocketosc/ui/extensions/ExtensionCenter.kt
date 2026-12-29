package io.pocketosc.ui.extensions

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.LocalActivity
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.pocketosc.PocketSession
import io.pocketosc.MainActivity
import io.pocketosc.R
import io.pocketosc.extensions.ExtensionCapability
import io.pocketosc.extensions.ExtensionRecord
import io.pocketosc.extensions.ExtensionSource
import io.pocketosc.extensions.ExtensionStatus
import io.pocketosc.extensions.ExtensionIndexChannel
import io.pocketosc.extensions.ExtensionIndexEntry
import io.pocketosc.extensions.PreparedExtension
import io.pocketosc.ui.*
import io.pocketosc.ui.networkAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ExtensionCenter(tools: PocketSession, close: () -> Unit) {
    val activity = LocalActivity.current as MainActivity
    val network = networkAction(activity)
    val context = LocalContext.current
    val installSuccess = stringResource(R.string.extensions_install_success)
    val installCancelled = stringResource(R.string.extensions_install_cancelled)
    val removedMessage = stringResource(R.string.extensions_removed)
    val permissionNeeded = stringResource(R.string.extensions_permission_needed)
    val installFailed = stringResource(R.string.extensions_install_failed)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<PreparedExtension?>(null) }
    var pendingRemoval by remember { mutableStateOf<ExtensionRecord?>(null) }
    var catalogUrl by remember { mutableStateOf("") }
    var catalogMessage by remember { mutableStateOf("") }
    var catalogBusy by remember { mutableStateOf<String?>(null) }
    var catalogSources by remember(tools) { mutableStateOf(tools.extensionIndexes.sources()) }
    var catalogSnapshots by remember(tools) {
        mutableStateOf(catalogSources.mapNotNull { url -> tools.extensionIndexes.cached(url)?.let { url to it } }.toMap())
    }
    val install = rememberLauncherForActivityResult(StartActivityForResult()) {
        val prepared = pending
        pending = null
        busy = false
        if (prepared != null && tools.extensionPackages.validateInstalled(prepared.packageInfo.manifest) != null) {
            tools.extensionPackages.removeClient(prepared.packageInfo.manifest.id)
            tools.extensions.put(ExtensionRecord(prepared.packageInfo.manifest))
            tools.extensionPackages.deleteStaged(prepared.packageInfo.manifest.id)
            message = installSuccess
        } else if (prepared != null) {
            tools.extensionPackages.deleteStaged(prepared.packageInfo.manifest.id)
            message = installCancelled
        }
    }
    val uninstall = rememberLauncherForActivityResult(StartActivityForResult()) {
        val record = pendingRemoval
        pendingRemoval = null
        if (record != null && tools.extensionPackages.installed(record.manifest) == null) {
            val id = record.manifest.id
            tools.extensionPackages.removeClient(id)
            tools.extensionPackages.deleteStaged(id)
            tools.extensionAdapters.remove(id)
            if (tools.extensionRoutes.speech.extensionId == id) tools.extensionRoutes.clear(io.pocketosc.extensions.ExtensionTask.SPEECH)
            if (tools.extensionRoutes.translation.extensionId == id) tools.extensionRoutes.clear(io.pocketosc.extensions.ExtensionTask.TRANSLATION)
            tools.extensions.remove(id)
            message = removedMessage
        } else if (record != null) message = installCancelled
    }
    val openUnknownSources = rememberLauncherForActivityResult(StartActivityForResult()) {
        val prepared = pending
        if (prepared != null && context.packageManager.canRequestPackageInstalls()) {
            install.launch(tools.extensionPackages.installIntent(prepared))
        } else {
            pending = null
            prepared?.packageInfo?.manifest?.id?.let(tools.extensionPackages::deleteStaged)
            busy = false
            message = permissionNeeded
        }
    }
    fun handOffForInstall(prepared: PreparedExtension) {
        pending = prepared
        if (context.packageManager.canRequestPackageInstalls()) {
            install.launch(tools.extensionPackages.installIntent(prepared))
        } else {
            openUnknownSources.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = "package:${context.packageName}".toUri()
            })
        }
    }
    fun refreshCatalog(url: String) {
        if (catalogBusy != null) return
        catalogBusy = url
        catalogMessage = ""
        scope.launch {
            try {
                val snapshot = tools.extensionIndexes.refresh(url)
                catalogSnapshots = catalogSnapshots + (url to snapshot)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                tools.extensionIndexes.cached(url)?.let { cached -> catalogSnapshots = catalogSnapshots + (url to cached) }
                catalogMessage = error.message ?: installFailed
            } finally {
                catalogBusy = null
            }
        }
    }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        message = ""
        scope.launch {
            try {
                val prepared = tools.extensionPackages.prepare(uri)
                handOffForInstall(prepared)
            } catch (error: Exception) {
                busy = false
                message = error.message ?: installFailed
            }
        }
    }
    PocketModal(close, ModalSize.CONTENT) { dismiss ->
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                GlyphTile(Glyph.Link, Color(0xff7963ce))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.extensions_center), style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold)
                    Note(stringResource(R.string.extensions_center_subtitle))
                }
                CloseExtensionCenter(dismiss)
            }
            val records = tools.extensions.installed
            if (records.isEmpty()) {
                EmptyExtensions()
            } else {
                SectionTitle(stringResource(R.string.extensions_available))
                Group {
                    records.forEachIndexed { index, record ->
                        ExtensionRow(record,
                            selectedSpeech = tools.extensionRoutes.speech.extensionId == record.routeId,
                            selectedTranslation = tools.extensionRoutes.translation.extensionId == record.routeId,
                            routesEnabled = tools.extensionRoutes.editingAllowed,
                            selectSpeech = { tools.extensionRoutes.select(io.pocketosc.extensions.ExtensionTask.SPEECH, record.routeId) },
                            selectTranslation = { tools.extensionRoutes.select(io.pocketosc.extensions.ExtensionTask.TRANSLATION, record.routeId) },
                            uninstall = {
                                if (record.source == ExtensionSource.PACKAGE) {
                                    pendingRemoval = record
                                    uninstall.launch(tools.extensionPackages.uninstallIntent(record.manifest))
                                } else {
                                    if (tools.extensionRoutes.speech.extensionId == record.routeId)
                                        tools.extensionRoutes.clear(io.pocketosc.extensions.ExtensionTask.SPEECH)
                                    if (tools.extensionRoutes.translation.extensionId == record.routeId)
                                        tools.extensionRoutes.clear(io.pocketosc.extensions.ExtensionTask.TRANSLATION)
                                }
                            })
                        if (index != records.lastIndex) RowDivider(true)
                    }
                }
            }
            SectionTitle(stringResource(R.string.extensions_catalog))
            Group {
                OutlinedTextField(catalogUrl, { catalogUrl = it.take(2048) },
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    label = { Text(stringResource(R.string.extensions_catalog_url)) }, singleLine = true)
                Note(stringResource(R.string.extensions_catalog_warning))
                ActionRow(stringResource(R.string.extensions_catalog_add), icon = Glyph.Add,
                    enabled = catalogUrl.isNotBlank() && catalogBusy == null,
                    onClick = {
                        try {
                            val source = catalogUrl.trim()
                            if (tools.extensionIndexes.addSource(source)) {
                                catalogSources = tools.extensionIndexes.sources()
                                catalogUrl = ""
                            }
                            refreshCatalog(source)
                        } catch (error: Exception) {
                            catalogMessage = error.message ?: installFailed
                        }
                    })
                if (catalogSources.isEmpty()) {
                    RowDivider(true)
                    Note(stringResource(R.string.extensions_catalog_not_loaded))
                }
                catalogSources.forEachIndexed { sourceIndex, source ->
                    RowDivider(true)
                    val snapshot = catalogSnapshots[source]
                    val loading = catalogBusy == source
                    ActionRow(source, icon = Glyph.Link,
                        value = stringResource(when {
                            loading -> R.string.extensions_catalog_loading
                            snapshot == null -> R.string.extensions_catalog_not_loaded
                            else -> R.string.extensions_catalog_refresh
                        }), onClick = { refreshCatalog(source) })
                    if (snapshot != null && snapshot.entries.isEmpty()) {
                        Note(stringResource(R.string.extensions_catalog_empty))
                    }
                    snapshot?.entries?.forEach { entry ->
                        CatalogEntryRow(entry,
                            alreadyInstalled = records.any { it.source == ExtensionSource.PACKAGE &&
                                it.manifest.id == entry.manifest.id && it.manifest.version == entry.manifest.version },
                            enabled = !busy && !loading && catalogBusy == null,
                            onInstall = {
                                busy = true
                                message = ""
                                scope.launch {
                                    try {
                                        handOffForInstall(tools.extensionPackages.prepare(entry))
                                    } catch (cancel: CancellationException) {
                                        throw cancel
                                    } catch (error: Exception) {
                                        busy = false
                                        message = error.message ?: installFailed
                                    }
                                }
                            })
                    }
                    ActionRow(stringResource(R.string.extensions_catalog_remove), icon = Glyph.Close,
                        enabled = catalogBusy == null, onClick = {
                            tools.extensionIndexes.removeSource(source)
                            catalogSources = tools.extensionIndexes.sources()
                            catalogSnapshots = catalogSnapshots - source
                        })
                    if (sourceIndex != catalogSources.lastIndex) RowDivider(true)
                }
            }
            if (catalogBusy != null) Note(stringResource(R.string.extensions_catalog_loading))
            if (catalogMessage.isNotBlank()) Note(catalogMessage)
            SectionTitle(stringResource(R.string.extensions_capabilities))
            Group {
                ActionRow(stringResource(R.string.extensions_discover_lan), icon = Glyph.Web,
                    value = stringResource(when {
                        tools.lanExtensionDiscovery.searching -> R.string.status_checking
                        tools.lanExtensionDiscovery.failed -> R.string.extensions_status_unavailable
                        else -> R.string.status_ready
                    }), onClick = {
                        network.request(notifications = false) { tools.startExtensionDiscovery() }
                    })
                RowDivider(true)
                ActionRow(stringResource(R.string.extensions_speech), icon = Glyph.Voice,
                    tint = Color(0xff3375cb), subtitle = stringResource(R.string.extensions_speech_help))
                if (tools.extensionRoutes.speech.extensionId != null) {
                    RowDivider(true)
                    ActionRow(stringResource(R.string.extensions_use_app_route), icon = Glyph.Voice,
                        value = stringResource(R.string.extensions_selected),
                        enabled = tools.extensionRoutes.editingAllowed,
                        onClick = { tools.extensionRoutes.clear(io.pocketosc.extensions.ExtensionTask.SPEECH) })
                }
                RowDivider(true)
                ActionRow(stringResource(R.string.extensions_translation), icon = Glyph.Translate,
                    tint = Color(0xff00856e), subtitle = stringResource(R.string.extensions_translation_help))
                if (tools.extensionRoutes.translation.extensionId != null) {
                    RowDivider(true)
                    ActionRow(stringResource(R.string.extensions_use_app_route), icon = Glyph.Translate,
                        value = stringResource(R.string.extensions_selected),
                        enabled = tools.extensionRoutes.editingAllowed,
                        onClick = { tools.extensionRoutes.clear(io.pocketosc.extensions.ExtensionTask.TRANSLATION) })
                }
                RowDivider(true)
                ActionRow(stringResource(R.string.extensions_import), icon = Glyph.Add,
                    tint = Color(0xffc56a20), subtitle = stringResource(R.string.extensions_import_help),
                    enabled = !busy, onClick = { picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) })
            }
            if (!tools.lanGranted) Note(stringResource(R.string.extensions_lan_permission))
            Note(stringResource(R.string.extensions_lan_plaintext))
            if (busy) Note(stringResource(R.string.extensions_installing))
            if (message.isNotBlank()) Note(message)
            Box(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Note(stringResource(R.string.extensions_architecture_status))
            }
        }
    }
}

@Composable
private fun CatalogEntryRow(entry: ExtensionIndexEntry, alreadyInstalled: Boolean, enabled: Boolean,
                            onInstall: () -> Unit) {
    val channel = stringResource(when (entry.channel) {
        ExtensionIndexChannel.STABLE -> R.string.extensions_catalog_stable
        ExtensionIndexChannel.EXPERIMENTAL -> R.string.extensions_catalog_experimental
        ExtensionIndexChannel.ARCHIVED -> R.string.extensions_catalog_archived
    })
    val capabilities = entry.manifest.capabilities.map {
        stringResource(if (it == ExtensionCapability.SPEECH_RECOGNITION) R.string.extensions_speech
            else R.string.extensions_translation)
    }.joinToString()
    val details = listOf(entry.manifest.version, channel, capabilities).joinToString(" · ")
    ActionRow(entry.manifest.name, subtitle = details, value = stringResource(
        if (alreadyInstalled) R.string.extensions_status_installed else R.string.extensions_catalog_install),
        icon = Glyph.Download, enabled = enabled && !alreadyInstalled && entry.channel != ExtensionIndexChannel.ARCHIVED,
        onClick = onInstall)
}

@Composable
private fun CloseExtensionCenter(close: () -> Unit) {
    RoundButton(Glyph.Close, stringResource(R.string.action_close), onClick = close)
}

@Composable
private fun EmptyExtensions() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 26.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Symbol(Glyph.Link, tint = MaterialTheme.colorScheme.primary, size = 42.dp)
            Text(stringResource(R.string.extensions_empty), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            Note(stringResource(R.string.extensions_empty_help))
        }
    }
}

@Composable
private fun ExtensionRow(record: ExtensionRecord, selectedSpeech: Boolean, selectedTranslation: Boolean,
                         routesEnabled: Boolean, selectSpeech: () -> Unit, selectTranslation: () -> Unit,
                         uninstall: () -> Unit) {
    val status = when (record.status) {
        ExtensionStatus.INSTALLED -> stringResource(if (record.source == ExtensionSource.LAN)
            R.string.extensions_status_available else R.string.extensions_status_installed)
        ExtensionStatus.DISABLED -> stringResource(R.string.extensions_status_disabled)
        ExtensionStatus.UNAVAILABLE -> stringResource(R.string.extensions_status_unavailable)
        ExtensionStatus.ERROR -> stringResource(R.string.extensions_status_error)
    }
    val speech = if (ExtensionCapability.SPEECH_RECOGNITION in record.manifest.capabilities)
        stringResource(R.string.extensions_speech) else null
    val translation = if (ExtensionCapability.TRANSLATION in record.manifest.capabilities)
        stringResource(R.string.extensions_translation) else null
    val capability = listOfNotNull(speech, translation, record.endpoint).joinToString(" · ")
    ActionRow(record.manifest.name, subtitle = capability, value = status, icon = Glyph.Link,
        tint = if (record.status == ExtensionStatus.INSTALLED) Color(0xff00856e) else MaterialTheme.colorScheme.outline)
    if (speech != null) ActionRow(stringResource(R.string.extensions_use_speech), value =
        stringResource(if (selectedSpeech) R.string.extensions_selected else R.string.extensions_not_selected),
        icon = Glyph.Voice, enabled = routesEnabled && record.status == ExtensionStatus.INSTALLED, onClick = selectSpeech)
    if (translation != null) ActionRow(stringResource(R.string.extensions_use_translation), value =
        stringResource(if (selectedTranslation) R.string.extensions_selected else R.string.extensions_not_selected),
        icon = Glyph.Translate, enabled = routesEnabled && record.status == ExtensionStatus.INSTALLED,
        onClick = selectTranslation)
    if (record.source == ExtensionSource.PACKAGE) {
        ActionRow(stringResource(R.string.extensions_remove), icon = Glyph.Close, tint = MaterialTheme.colorScheme.error,
            enabled = routesEnabled, onClick = uninstall)
    } else if (selectedSpeech || selectedTranslation) {
        ActionRow(stringResource(R.string.extensions_stop_using), icon = Glyph.Close,
            enabled = routesEnabled, onClick = uninstall)
    }
}
