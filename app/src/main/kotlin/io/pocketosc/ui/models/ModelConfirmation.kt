package io.pocketosc.ui.models

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.components.ComponentLibrary
import io.pocketosc.components.DownloadEstimate
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.componentId
import io.pocketosc.translation.*
import io.pocketosc.ui.BlurDialogBackground
import io.pocketosc.ui.Disclosure
import io.pocketosc.ui.Note
import io.pocketosc.ui.settings.rememberOpenLink
import java.util.Locale
import kotlinx.coroutines.CancellationException

internal fun modelSource(id: String): String? = when (id) {
    ASR_COMPONENT -> ASR_SOURCE
    ASR_QNN_COMPONENT -> ASR_QNN_SOURCE
    MT_COMPONENT -> MT_SOURCE
    PoseModels.FULL.componentId, PoseModels.LITE.componentId ->
        "https://ai.google.dev/edge/mediapipe/solutions/vision/pose_landmarker"
    PoseModels.FIT1.componentId -> "https://huggingface.co/momolesang/InstantHMR"
    else -> null
}

@Composable
internal fun ConfirmModelAction(tools: PocketSession, request: ModelRequest, removing: Boolean,
                                dismiss: () -> Unit, accept: () -> Unit) {
    val (ids, action) = request
    val library = tools.components
    val state = library[ids.first()]
    val installing = action == ModelAction.DOWNLOAD || action == ModelAction.PACK
    val roots = library.requested
    var estimate by remember(request, roots) { mutableStateOf<DownloadEstimate?>(null) }
    var failed by remember(request, roots) { mutableStateOf(false) }
    LaunchedEffect(request, roots) {
        if (installing) try { estimate = library.estimate(ids) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    val valid = when (action) {
        ModelAction.PACK -> ids == tools.captionPack()
        ModelAction.DOWNLOAD -> state.canDownload
        ModelAction.CANCEL -> state.canPause
        ModelAction.REMOVE -> state.removable
    }
    val allowed = valid && !removing && (!installing || estimate?.sufficient == true)
    val label = stringResource(when (action) {
        ModelAction.DOWNLOAD, ModelAction.PACK -> if (ids.any { library[it].resumable }) R.string.models_resume else R.string.models_download
        ModelAction.CANCEL -> R.string.models_cancel
        ModelAction.REMOVE -> if (state.installed) R.string.models_remove else R.string.models_clear
    })
    AlertDialog(onDismissRequest = dismiss, title = { Text(label) }, text = {
        BlurDialogBackground()
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(ids.joinToString(" + ") { library.catalog[it].title }, fontWeight = FontWeight.SemiBold)
            when {
                failed || !valid -> Note(stringResource(R.string.models_changed), true)
                installing -> {
                    val quote = estimate
                    if (quote != null) {
                        QuoteRow(stringResource(R.string.models_size), quote.cost.download)
                        QuoteRow(stringResource(R.string.models_growth), quote.cost.growth)
                        QuoteRow(stringResource(R.string.models_space), quote.required)
                        QuoteRow(stringResource(R.string.models_free), quote.free)
                        if (!quote.sufficient) Note(stringResource(R.string.models_insufficient), true)
                    } else Note(stringResource(R.string.models_calculating))
                    Note(stringResource(R.string.models_download_help))
                    if (ids.any { library[it].resumable }) Note(stringResource(R.string.models_resume_help))
                    FileList(library, ids)
                }
                action == ModelAction.CANCEL -> Note(stringResource(R.string.models_cancel_confirm))
                else -> Note(stringResource(R.string.models_remove_confirm, storageSize(state.disk)))
            }
        }
    }, confirmButton = {
        TextButton(enabled = allowed, onClick = accept) {
            Text(label, color = if (installing || !allowed) LocalContentColor.current else MaterialTheme.colorScheme.error)
        }
    }, dismissButton = { TextButton(onClick = dismiss, enabled = !removing) { Text(stringResource(R.string.action_back)) } })
}

@Composable
private fun QuoteRow(title: String, bytes: Long) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f))
        Text(storageSize(bytes), fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun FileList(library: ComponentLibrary, ids: List<String>) {
    var expanded by remember { mutableStateOf(false) }
    val link = rememberOpenLink()
    val plan = ids.flatMap(library.catalog::plan).distinct().filterNot { library[it].installed }
    TextButton(onClick = { expanded = !expanded }) {
        Text(stringResource(if (expanded) R.string.models_hide else R.string.models_more))
    }
    Disclosure(expanded) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for (id in plan) {
                val component = library.catalog[id]
                Text(component.title, fontWeight = FontWeight.SemiBold)
                for (file in component.files) Note(file.name + " · " + String.format(Locale.ROOT, "%,d B", file.bytes))
            }
        }
    }
    for (id in ids) modelSource(id)?.let { url ->
        TextButton(onClick = { link(url) }) {
            Text(library.catalog[id].title + " · " + stringResource(R.string.models_source))
        }
    }
}
