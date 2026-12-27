package io.pocketosc.ui.models

import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.MainActivity
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.components.*
import io.pocketosc.pose.*
import io.pocketosc.translation.*
import io.pocketosc.ui.*
import io.pocketosc.ui.settings.rememberOpenLink

@Composable
internal fun ModelList(activity: MainActivity, category: ModelSection, scroll: LazyListState,
                       request: (ModelRequest) -> Unit, dismiss: () -> Unit) {
    val tools = activity.tools
    val library = tools.components
    val offline = tools.offline
    fun unavailable() = Toast.makeText(activity, R.string.models_changed, Toast.LENGTH_SHORT).show()
    LazyColumn(Modifier.fillMaxSize(), state = scroll,
        contentPadding = PaddingValues(start = 15.dp, end = 15.dp, top = 9.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)) {
        when (category) {
            ModelSection.VOICE -> {
                item("pack") { CaptionPack(tools, request) }
                item("asr") { SectionTitle(stringResource(R.string.warm_asr)) }
                val engines = SpeechBackend.entries.filter {
                    it == SpeechBackend.CPU || offline.backendSupported(it) || library[it.component].disk > 0
                }.sortedByDescending { it == offline.recommended }
                items(engines, key = { it.component }) { backend ->
                    val mobile = backend == SpeechBackend.QNN
                    val recommended = if (backend == offline.recommended && engines.size > 1)
                        " · " + stringResource(R.string.models_recommended) else ""
                    ComponentCard(library, backend.component, if (mobile) Glyph.Bolt else Glyph.Voice,
                        (if (mobile) backend.title else stringResource(R.string.models_cpu)) + recommended,
                        request, selected = backend == offline.speechBackend, inUse = offline.offlineBenchmarkBlocked,
                        select = { if (!offline.selectSpeechBackend(backend)) unavailable() })
                }
                item("mt") { SectionTitle(stringResource(R.string.warm_mt)) }
                item(MT_COMPONENT) {
                    ComponentCard(library, MT_COMPONENT, Glyph.Translate, stringResource(R.string.models_translate),
                        request, inUse = offline.offlineBenchmarkBlocked || tools.chat.translate)
                }
            }
            ModelSection.BODY -> {
                item("body-info") {
                    Intro(stringResource(if (activity.ui.active) R.string.models_tracking else R.string.models_storage))
                }
                items(PoseModels.values().toList(), key = { it.componentId }) { pose ->
                    val selected = activity.ui.model == pose
                    ComponentCard(library, pose.componentId, Glyph.Body, notice(pose.description),
                        request, selected = selected, extra = notice(pose.hardwareNotice),
                        inUse = selected && activity.ui.cameraOpen, select = {
                            if (activity.models.ready(pose)) {
                                activity.selectModel(pose)
                                dismiss()
                            } else unavailable()
                        })
                }
            }
            ModelSection.RUNTIMES -> {
                item("runtime-info") { Intro(stringResource(R.string.models_usage_note)) }
                items(library.runtimes, key = { it.id }) { runtime ->
                    ComponentCard(library, runtime.id, Glyph.Models, "v" + runtime.version.replace("-", " · EP "), request)
                }
            }
        }
    }
}

@Composable
private fun Intro(text: String) {
    Box(Modifier.padding(horizontal = 6.dp, vertical = 3.dp)) { Note(text) }
}

@Composable
private fun CaptionPack(tools: PocketSession, request: (ModelRequest) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val missing = tools.captionPack()
    Column(Modifier.fillMaxWidth().background(colors.primaryContainer.copy(alpha = .78f),
        RoundedCornerShape(22.dp)).padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Symbol(Glyph.Voice, tint = colors.primary)
            Text(stringResource(R.string.models_pack), Modifier.weight(1f), color = colors.onPrimaryContainer,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (tools.speechReady) StatusPill(stringResource(R.string.status_ready))
        }
        Text(stringResource(R.string.models_pack_info), color = colors.onPrimaryContainer,
            style = MaterialTheme.typography.bodySmall)
        if (missing.isNotEmpty()) PrimaryAction(stringResource(R.string.models_pack_install), icon = Glyph.Download) {
            request(ModelRequest(missing, ModelAction.PACK))
        }
    }
}

@Composable
private fun ComponentCard(
    library: ComponentLibrary, id: String, icon: Glyph, description: String,
    request: (ModelRequest) -> Unit, selected: Boolean = false, inUse: Boolean = false,
    extra: String = "", select: (() -> Unit)? = null,
) {
    val spec = library.catalog[id]
    val state = library[id]
    val colors = MaterialTheme.colorScheme
    val current = selected && state.ready
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val label = if (state.disk > 0) stringResource(R.string.models_disk, storageSize(state.disk))
        else stringResource(R.string.models_more)
    val tint = if (current) colors.primary else colors.onSurfaceVariant
    val outline = if (current) colors.primary.copy(alpha = .34f) else colors.outlineVariant.copy(alpha = .32f)
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(23.dp),
        color = colors.surface.copy(alpha = if (LocalGlassPanel.current) .80f else 1f),
        contentColor = colors.onSurface, border = BorderStroke(if (current) 1.dp else .6.dp, outline)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth / LocalDensity.current.fontScale < 271.dp
            Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Box(Modifier.size(33.dp).background(tint.copy(alpha = .10f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        Symbol(icon, size = 19.dp, tint = tint)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        val title = if (id == ASR_QNN_COMPONENT) spec.title.substringBefore(" · ") else spec.title
                        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Note(description)
                    }
                    if (!stacked) ComponentButton(library, id, selected, inUse, request, select)
                }
                if (stacked) Box(Modifier.padding(top = 8.dp).align(Alignment.End)) {
                    ComponentButton(library, id, selected, inUse, request, select)
                }
                val messages = buildList {
                    if (extra.isNotBlank()) add(extra)
                    if (state.canDownload && !state.resumable)
                        add(stringResource(R.string.models_remaining, storageSize(state.remaining)))
                    if (!state.ready && spec.requires.isNotEmpty())
                        add(stringResource(R.string.models_dependencies, library.dependencies(id)))
                    if (state.requiredBy.isNotEmpty())
                        add(stringResource(R.string.models_dependents, state.requiredBy))
                }
                if (messages.isNotEmpty() || state.busy || state.resumable || state.error.isNotBlank()) {
                    Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (message in messages) Note(message)
                        if (state.busy || state.resumable && state.canDownload) ComponentProgress(state)
                        StatusNote(state.error, error = true)
                    }
                }
                Spacer(Modifier.height(6.dp))
                val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "File details")
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .heightIn(min = if (LocalQuestWindow.current) 49.dp else 41.dp).padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (expanded) stringResource(R.string.models_hide) else label, Modifier.weight(1f),
                        color = colors.primary, style = MaterialTheme.typography.labelMedium)
                    if (inUse && state.removable) Note(stringResource(R.string.status_in_use))
                    Symbol(Glyph.Down, Modifier.rotate(rotation), size = 16.dp, tint = colors.primary)
                }
                Disclosure(expanded) {
                    val link = rememberOpenLink()
                    val source = modelSource(id)
                    Column(Modifier.padding(bottom = 7.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider(color = colors.outlineVariant)
                        for (file in spec.files) Note(file.name + " · " + storageSize(file.bytes))
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            if (source != null) TextButton(onClick = { link(source) }) {
                                Text(stringResource(R.string.models_source))
                            }
                            if (state.removable && !inUse) TextButton(onClick = { request(ModelRequest(id, ModelAction.REMOVE)) }) {
                                Text(stringResource(if (state.installed) R.string.models_remove else R.string.models_clear),
                                    color = colors.error)
                            }
                        }
                    }
                }
                if (state.canPause) TextButton(onClick = { request(ModelRequest(id, ModelAction.CANCEL)) }) {
                    Text(stringResource(R.string.models_cancel), color = colors.error)
                }
            }
        }
    }
}

@Composable
private fun ComponentButton(
    library: ComponentLibrary, id: String, selected: Boolean, inUse: Boolean,
    request: (ModelRequest) -> Unit, select: (() -> Unit)?,
) {
    val state = library[id]
    when {
        state.ready && select != null && !selected -> Button(onClick = select, enabled = !inUse) {
            Text(stringResource(R.string.models_choose))
        }
        state.ready -> StatusPill(stringResource(if (selected) R.string.models_selected else R.string.models_installed))
        state.canPause -> OutlinedButton(onClick = { library.pause(id) }) { Text(stringResource(R.string.models_pause)) }
        state.canDownload -> Button(onClick = { request(ModelRequest(id, ModelAction.DOWNLOAD)) }) {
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

@Composable
private fun ComponentProgress(state: ComponentState) {
    val fraction = (state.bytes.toFloat() / state.total.coerceAtLeast(1L)).coerceIn(0f, 1f)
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
