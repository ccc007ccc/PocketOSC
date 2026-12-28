package io.pocketosc.ui.models

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.components.ComponentLibrary
import io.pocketosc.components.DownloadEstimate
import io.pocketosc.components.acceptsProgress
import io.pocketosc.components.modelSource
import io.pocketosc.ui.Disclosure
import io.pocketosc.ui.LocalOpenModels
import io.pocketosc.ui.ModelSection
import io.pocketosc.ui.Note
import io.pocketosc.ui.PocketAlert
import io.pocketosc.ui.settings.QnnLicenseLink
import io.pocketosc.ui.settings.rememberOpenLink
import java.util.Locale
import kotlinx.coroutines.CancellationException

/** Count the remaining bytes of a component itself. A root's remaining bytes
 * also include shared dependencies, which appear on their own lines below. */
internal fun ComponentLibrary.remainingFileBytes(id: String) =
    (catalog[id].transferBytes - this[id].ownBytes).coerceAtLeast(0L)

@Composable
internal fun ConfirmModelAction(tools: PocketSession, request: ModelRequest, busy: Boolean, error: Int,
                                dismiss: () -> Unit, pickFile: (Map<String, Long>) -> Unit,
                                accept: (Map<String, Long>) -> Unit) {
    val (ids, action) = request
    val library = tools.components
    val state = library[ids.first()]
    val installing = request.installing
    val roots = library.requested
    val all = if (installing) ids.flatMap(library.catalog::plan).distinct() else emptyList()
    val pending = if (installing) library.pendingPlan(ids) else emptyMap()
    val plan = pending.keys.toList()
    val engines = if (installing) library.missingEngines(ids) else emptyList()
    val archive = library.engineArchive?.takeIf { engines.isNotEmpty() }
    var local by rememberSaveable(request) { mutableStateOf(false) }
    val importing = archive != null && (archive.url == null || local)
    val network = if (importing) plan - engines.toSet() else plan
    // Progress on a shared dependency must not restart the disk query for every chunk.
    // Re-estimate on a different file set and invalidate the quote if saved bytes are lost.
    val baseline = remember(request, roots, plan) { pending }
    var estimate by remember(request, roots, plan) { mutableStateOf<DownloadEstimate?>(null) }
    var failed by remember(request, roots, plan) { mutableStateOf(false) }
    LaunchedEffect(request, roots, plan) {
        if (installing) try { estimate = library.estimate(ids) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    val valid = request.valid(tools) && baseline.acceptsProgress(pending)
    val allowed = valid && !busy && (!installing || estimate?.sufficient == true)
    val label = stringResource(when (action) {
        ModelAction.DOWNLOAD, ModelAction.PACK -> when {
            importing && network.isNotEmpty() -> R.string.models_archive_continue
            importing -> R.string.models_archive_choose
            ids.any { library[it].resumable } -> R.string.models_resume
            else -> R.string.models_download
        }
        ModelAction.CANCEL -> R.string.models_cancel
        ModelAction.REMOVE -> if (state.installed) R.string.models_remove else R.string.models_clear
    })
    val title = when {
        request.feature != null -> stringResource(R.string.models_prepare_task, stringResource(request.feature.title))
        installing && ids.size == 1 -> library.catalog[ids.first()].title
        installing -> stringResource(R.string.models_prepare)
        else -> label
    }
    val open = LocalOpenModels.current
    PocketAlert(onDismissRequest = dismiss, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (!installing) Text(library.catalog[ids.first()].title, fontWeight = FontWeight.SemiBold)
            when {
                busy -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Note(stringResource(if (installing) R.string.status_checking else R.string.models_removing))
                }
                failed || !valid -> Note(stringResource(R.string.models_changed), true)
                installing -> {
                    if (importing && error != 0) Note(stringResource(error), error = true)
                    if (ids.size == 1 && ids.first() == tools.offline.npuDownloadId) {
                        Note(stringResource(R.string.models_npu_about))
                        Note(stringResource(R.string.models_npu_use))
                    }
                    if (request.feature != null) {
                        Note(stringResource(R.string.models_manual_help))
                        TextButton(onClick = { dismiss(); open(ModelSection.VOICE) }) {
                            Text(stringResource(R.string.models_alternatives))
                        }
                    }
                    if (importing) {
                        if (archive.url != null) TextButton(onClick = { local = false }) {
                            Text(stringResource(R.string.models_archive_online))
                        }
                        FileGroup(R.string.models_archive_import, library, engines)
                        Note(stringResource(R.string.models_archive_help, storageSize(archive.bytes)))
                        SelectionContainer {
                            Text(archive.name, style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary)
                        }
                        if (network.isNotEmpty()) Note(stringResource(R.string.models_archive_then_download))
                    }
                    // A one-file prompt already names the component in its heading and quotes its size below.
                    if (network.isNotEmpty() && (request.feature != null || network != ids || ids.size > 1)) {
                        FileGroup(R.string.models_download, library, network)
                    }
                    if (plan.size < all.size) {
                        val reused = ids.filter { library[it].installed }
                        if (reused.isNotEmpty()) Text(reused.joinToString(" · ") { library.catalog[it].title },
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Note(stringResource(R.string.models_reuse_files))
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val quote = estimate
                    if (quote != null) {
                        // Use the same progress snapshot for the total, per-file rows and consent.
                        QuoteRow(stringResource(R.string.models_size), network.sumOf(library::remainingFileBytes))
                        QuoteRow(stringResource(R.string.models_growth), quote.cost.growth)
                        QuoteRow(stringResource(R.string.models_space), quote.required)
                        QuoteRow(stringResource(R.string.models_free), quote.free)
                        if (!quote.sufficient) Note(stringResource(R.string.models_insufficient), true)
                    } else Note(stringResource(R.string.models_calculating))
                    if (network.isNotEmpty()) {
                        if (library.needsQnnLicense(network)) {
                            Note(stringResource(R.string.models_qnn_terms))
                            QnnLicenseLink()
                        }
                        Note(stringResource(R.string.models_download_help))
                        if (ids.any { library[it].resumable }) Note(stringResource(R.string.models_resume_help))
                    }
                    FileList(library, ids, plan, canImport = archive?.url != null && !importing) { local = true }
                }
                action == ModelAction.CANCEL -> Note(stringResource(R.string.models_cancel_confirm))
                else -> Note(stringResource(R.string.models_remove_confirm, storageSize(state.disk)))
            }
        }
    }, confirmButton = {
        TextButton(enabled = allowed, onClick = { if (importing) pickFile(pending) else accept(pending) }) {
            Text(label, color = if (installing || !allowed) LocalContentColor.current else MaterialTheme.colorScheme.error)
        }
    }, dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text(stringResource(R.string.action_back)) } })
}

@Composable
private fun FileGroup(title: Int, library: ComponentLibrary, ids: List<String>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        for (id in ids) QuoteRow(library.catalog[id].title, library.remainingFileBytes(id))
    }
}

@Composable
private fun QuoteRow(title: String, bytes: Long) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f))
        Text(storageSize(bytes), fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun FileList(library: ComponentLibrary, ids: List<String>, plan: List<String>, canImport: Boolean,
                     importInstead: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val link = rememberOpenLink()
    TextButton(onClick = { expanded = !expanded }) {
        Text(stringResource(if (expanded) R.string.models_hide else R.string.models_more))
    }
    Disclosure(expanded) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (canImport) TextButton(onClick = { expanded = false; importInstead() }) {
                Text(stringResource(R.string.models_archive_import))
            }
            for (id in plan) {
                val component = library.catalog[id]
                Text(component.title, fontWeight = FontWeight.SemiBold)
                for (file in component.files) Note(file.name + " · " + String.format(Locale.ROOT, "%,d B", file.bytes))
            }
        }
    }
    for (id in ids) modelSource(id)?.let { url ->
        TextButton(onClick = { link(url) }) {
            val source = stringResource(R.string.models_source)
            Text(if (ids.size == 1) source else library.catalog[id].title + " · " + source)
        }
    }
}
