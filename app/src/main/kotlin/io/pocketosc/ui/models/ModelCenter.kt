package io.pocketosc.ui.models

import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pocketosc.MainActivity
import io.pocketosc.R
import io.pocketosc.components.*
import io.pocketosc.pose.*
import io.pocketosc.translation.*
import io.pocketosc.ui.CompactAction
import io.pocketosc.ui.Disclosure
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.GlyphTile
import io.pocketosc.ui.ModelSection
import io.pocketosc.ui.Note
import io.pocketosc.ui.Panel
import io.pocketosc.ui.PocketSheet
import io.pocketosc.ui.PrimaryAction
import io.pocketosc.ui.SectionTitle
import io.pocketosc.ui.Segments
import io.pocketosc.ui.StatusNote
import io.pocketosc.ui.StatusPill
import io.pocketosc.ui.Symbol
import io.pocketosc.ui.networkAction
import io.pocketosc.ui.notice
import io.pocketosc.ui.settings.rememberOpenLink
import java.util.Locale
import kotlinx.coroutines.launch

internal fun storageSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0)
    bytes >= 1L shl 20 -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
    bytes >= 1024 -> String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0)
    else -> "$bytes B"
}

internal enum class ModelAction { DOWNLOAD, PACK, CANCEL, REMOVE }
internal data class ModelRequest(val ids: List<String>, val action: ModelAction) {
    constructor(id: String, action: ModelAction) : this(listOf(id), action)
}

@Composable
internal fun ModelCenter(activity: MainActivity, initial: ModelSection, close: () -> Unit) {
    val tools = activity.tools
    val library = tools.components
    val session = tools.offline
    val notify = networkAction(activity, localNetwork = false)
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(initial) }
    var request by remember { mutableStateOf<ModelRequest?>(null) }
    var removing by remember { mutableStateOf(false) }
    val change = { value: ModelRequest -> request = value }
    fun unavailable() = Toast.makeText(activity, R.string.models_changed, Toast.LENGTH_SHORT).show()
    val tabs = listOf(stringResource(R.string.models_speech), stringResource(R.string.models_body),
        stringResource(R.string.models_runtimes))
    PocketSheet(stringResource(R.string.models_center), close) {
        Segments(tabs, tab.ordinal) { tab = ModelSection.entries[it] }
        val progress = library.downloadProgress()
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.models_usage, storageSize(library.disk)), Modifier.weight(1f),
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (progress != null) CompactAction(stringResource(R.string.models_pause_all)) { library.pauseAll() }
            else if (library.checking) StatusPill(stringResource(R.string.status_checking), active = false)
        }
        if (progress != null) {
            LinearProgressIndicator({ progress.percent / 100f }, Modifier.fillMaxWidth())
            if (library.backgroundLimited) Note(stringResource(R.string.models_background), error = true)
        }
        when (tab) {
            ModelSection.VOICE -> {
                val missing = tools.captionPack()
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GlyphTile(Glyph.Voice)
                        Text(stringResource(R.string.models_pack), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        if (tools.speechReady) StatusPill(stringResource(R.string.status_ready))
                    }
                    Note(stringResource(R.string.models_pack_info))
                    if (missing.isNotEmpty()) PrimaryAction(stringResource(R.string.models_pack_install), icon = Glyph.Download) {
                        request = ModelRequest(missing, ModelAction.PACK)
                    }
                }
                SectionTitle(stringResource(R.string.warm_asr))
                val engines = SpeechBackend.entries.filter {
                    session.backendSupported(it) || library[it.component].disk > 0 || it == SpeechBackend.CPU
                }.sortedByDescending { it == session.recommended }
                for (backend in engines) key(backend) {
                    val detail = stringResource(if (backend == SpeechBackend.QNN) R.string.models_mobile else R.string.models_cpu)
                    val recommended = if (backend == session.recommended && engines.size > 1)
                        " · " + stringResource(R.string.models_recommended) else ""
                    ModelItem(library, backend.component, detail + recommended, change, selected = session.speechBackend == backend,
                        inUse = session.offlineBenchmarkBlocked, select = {
                            if (!session.selectSpeechBackend(backend)) unavailable()
                        })
                }
                SectionTitle(stringResource(R.string.warm_mt))
                ModelItem(library, MT_COMPONENT, stringResource(R.string.models_translate), change,
                    inUse = session.offlineBenchmarkBlocked || tools.chat.translate)
            }
            ModelSection.BODY -> {
                Note(stringResource(if (activity.ui.active) R.string.models_tracking else R.string.models_storage))
                for (model in PoseModels.values()) key(model) {
                    val current = activity.ui.model == model
                    ModelItem(library, model.componentId, notice(model.description), change, selected = current,
                        extra = notice(model.hardwareNotice), inUse = current && activity.ui.cameraOpen,
                        select = {
                            if (activity.models.ready(model)) {
                                activity.selectModel(model)
                                close()
                            } else unavailable()
                        })
                }
            }
            ModelSection.RUNTIMES -> {
                Note(stringResource(R.string.models_usage_note))
                for (runtime in library.runtimes) key(runtime.id) {
                    ModelItem(library, runtime.id, "v" + runtime.version.replace("-", " · EP "), change)
                }
            }
        }
    }
    request?.let { operation ->
        val id = operation.ids.first()
        ConfirmModelAction(tools, operation, removing, { if (!removing) request = null }) {
            when (operation.action) {
                ModelAction.DOWNLOAD, ModelAction.PACK -> {
                    request = null
                    notify {
                        if (operation.action == ModelAction.PACK && tools.captionPack() != operation.ids ||
                            !library.downloadAll(operation.ids)) unavailable()
                    }
                }
                ModelAction.CANCEL -> {
                    request = null
                    if (!library.cancel(id)) unavailable()
                }
                ModelAction.REMOVE -> {
                    val model = PoseModels.values().find { it.componentId == id }
                    if (model != null || library.catalog[id].kind == Kind.RUNTIME) {
                        request = null
                        if (model != null && activity.ui.model == model && activity.ui.cameraOpen || !library.remove(id))
                            unavailable()
                    } else {
                        removing = true
                        scope.launch {
                            try { if (!session.removeOfflineModel(id)) unavailable() }
                            finally { removing = false; request = null }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelItem(library: ComponentLibrary, id: String, description: String, change: (ModelRequest) -> Unit,
                      selected: Boolean = false, inUse: Boolean = false, extra: String = "", select: (() -> Unit)? = null) {
    val spec = library.catalog[id]
    val state = library[id]
    val link = rememberOpenLink()
    val source = modelSource(id)
    var details by rememberSaveable(id) { mutableStateOf(false) }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(spec.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 19.sp)
                Note(description)
            }
            when {
                state.ready && select != null && !selected -> Button(onClick = select, enabled = !inUse) {
                    Text(stringResource(R.string.models_choose))
                }
                state.ready -> StatusPill(stringResource(if (selected) R.string.models_selected else R.string.models_installed))
                state.canPause -> OutlinedButton(onClick = { library.pause(id) }) { Text(stringResource(R.string.models_pause)) }
                state.canDownload -> Button(onClick = { change(ModelRequest(id, ModelAction.DOWNLOAD)) }) {
                    Text(stringResource(when {
                        state.error.isNotEmpty() -> R.string.action_retry
                        state.resumable -> R.string.models_resume
                        state.installed -> R.string.models_repair
                        else -> R.string.models_download
                    }))
                }
                else -> StatusPill(stringResource(when (state.phase) {
                    Phase.CHECKING, Phase.VERIFYING -> R.string.status_checking
                    Phase.PAUSING -> R.string.models_pausing
                    Phase.REMOVING -> R.string.models_removing
                    Phase.UNSUPPORTED -> R.string.models_incompatible
                    else -> R.string.models_fetching
                }), active = false)
            }
        }
        if (extra.isNotBlank()) Note(extra)
        if (state.error.isNotBlank()) StatusNote(state.error, error = true)
        if (state.busy || state.resumable && state.canDownload) ComponentProgress(state)
        else if (state.canDownload) Note(stringResource(R.string.models_remaining, storageSize(state.remaining)))
        if (!state.ready && spec.requires.isNotEmpty()) Note(stringResource(R.string.models_dependencies, library.dependencies(id)))
        if (state.requiredBy.isNotEmpty()) Note(stringResource(R.string.models_dependents, state.requiredBy))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { details = !details }, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp)) {
                Text(if (details) stringResource(R.string.models_hide) else if (state.disk > 0)
                    stringResource(R.string.models_disk, storageSize(state.disk)) else stringResource(R.string.models_more),
                    modifier = Modifier.weight(1f), fontSize = 12.sp)
                if (!details) Symbol(Glyph.Down, size = 13.dp)
            }
            Spacer(Modifier.width(12.dp))
            when {
                state.canPause -> TextButton(onClick = { change(ModelRequest(id, ModelAction.CANCEL)) }) {
                    Text(stringResource(R.string.models_cancel), color = MaterialTheme.colorScheme.error)
                }
                state.removable && inUse -> Note(stringResource(R.string.status_in_use))
                state.removable -> TextButton(onClick = { change(ModelRequest(id, ModelAction.REMOVE)) }) {
                    Text(stringResource(if (state.installed) R.string.models_remove else R.string.models_clear),
                        color = MaterialTheme.colorScheme.error)
                }
            }
        }
        Disclosure(details) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (file in spec.files) Note(file.name + " · " + storageSize(file.bytes))
                if (source != null) TextButton(onClick = { link(source) }) { Text(stringResource(R.string.models_source)) }
            }
        }
    }
}

@Composable
private fun ComponentProgress(state: ComponentState) {
    val fraction = (state.bytes.toFloat() / state.total).coerceIn(0f, 1f)
    val animated by animateFloatAsState(fraction, tween(160), label = "download")
    LinearProgressIndicator({ animated }, Modifier.fillMaxWidth())
    val status = when (state.phase) {
        Phase.MISSING -> stringResource(R.string.models_paused)
        Phase.VERIFYING -> stringResource(R.string.status_checking)
        else -> notice(state.detail)
    }
    Note(listOfNotNull(status.ifBlank { null }, "${(fraction * 100).toInt()}%",
        stringResource(R.string.models_remaining, storageSize(state.remaining)),
        if (state.speed > 0 && state.phase == Phase.DOWNLOADING) storageSize(state.speed) + "/s" else null)
        .joinToString(" · "))
}
