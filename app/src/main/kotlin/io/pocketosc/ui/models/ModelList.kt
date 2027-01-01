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
import kotlinx.coroutines.launch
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
                       request: (ModelRequest) -> Unit, dismiss: () -> Unit, summary: (@Composable () -> Unit)? = null) {
    val tools = activity.tools
    val library = tools.components
    val offline = tools.offline
    val scope = rememberCoroutineScope()
    var test by remember { mutableStateOf<BenchmarkTarget?>(null) }
    test?.let { entry -> OfflinePerformanceDialog(tools, entry) { test = null } }
    var settings by rememberSaveable { mutableStateOf(false) }
    if (settings) ServiceSelection(tools, request) { settings = false }
    fun unavailable() = Toast.makeText(activity, R.string.models_changed, Toast.LENGTH_SHORT).show()
    LazyColumn(Modifier.fillMaxSize(), state = scroll,
        contentPadding = PaddingValues(start = 15.dp, end = 15.dp, top = 9.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)) {
        if (summary != null) item("summary") { Column { summary() } }
        when (category) {
            ModelSection.VOICE -> {
                val engines = SpeechBackend.entries.filter {
                    offline.backendSupported(it) || library[it.component].disk > 0
                }.sortedWith(compareByDescending<SpeechBackend> { it == offline.recommended }
                    .thenBy { library.catalog[it.component].installedBytes })
                val translators = TextModel.entries.sortedWith(compareByDescending<TextModel> { it == offline.recommendedText }
                    .thenBy { library.catalog[it.component].installedBytes })
                item("pack") {
                    CaptionPack(tools, request, { settings = true }) { asr ->
                        // Keep the list stable after selection and jump directly to the selected model.
                        val start = if (summary == null) 0 else 1
                        val header = start + if (asr) 1 else 2 + engines.size
                        val index = if (asr) engines.indexOf(offline.speechBackend) else translators.indexOf(offline.textModel)
                        scope.launch { scroll.animateScrollToItem(if (index > 0) header + index + 1 else header) }
                    }
                }
                item("asr") { SectionTitle(stringResource(R.string.warm_asr)) }
                items(engines, key = { it.component }) { backend ->
                    val selected = tools.routes.local(true) && backend == offline.speechBackend
                    val device = offline.preferredDevice(backend)
                    val info = when {
                        backend.qnn -> listOfNotNull("NPU", "QNN", qnnDeviceSoc).joinToString(" · ")
                        backend.gguf -> offline.deviceOptions
                        else -> "CPU"
                    }
                    val description = listOfNotNull(info, if (backend == offline.recommended)
                        stringResource(R.string.models_recommended) else null).joinToString(" · ")
                    val detail = stringResource(when (backend) {
                        SpeechBackend.SENSE_VOICE -> R.string.models_small
                        SpeechBackend.QNN_LITE, SpeechBackend.CPU_LITE -> R.string.models_cpu_lite
                        else -> R.string.models_cpu_full
                    }) + if (backend.qnn && qnnDeviceSoc != "SM8750")
                        " · " + stringResource(R.string.models_unverified) else ""
                    ComponentCard(library, backend.component, if (backend.qnn) Glyph.Bolt else Glyph.Voice,
                        description, request, selected, offline.offlineBenchmarkBlocked, detail, select = {
                            if (!tools.useLocalModel(backend, null, device)) unavailable()
                        }, benchmark = { test = BenchmarkInventory(tools).recognition(backend) }, deviceChoice = {
                            if (backend.gguf) DeviceChoice(tools, backend.component, device) {
                                if (!tools.useLocalModel(backend, null, it)) unavailable()
                            }
                        })
                }
                item("mt") { SectionTitle(stringResource(R.string.warm_mt)) }
                items(translators, key = { it.component }) { model ->
                    val selected = tools.routes.local(false) && model == offline.textModel
                    val device = offline.preferredDevice(model)
                    val engine = offline.deviceOptions
                    val recommended = if (model == offline.recommendedText)
                        " · " + stringResource(R.string.models_recommended) else ""
                    ComponentCard(library, model.component, Glyph.Translate, engine + recommended,
                        request, selected, offline.offlineBenchmarkBlocked, stringResource(when (model) {
                            TextModel.STANDARD -> R.string.models_mt_standard
                            TextModel.LIGHT -> R.string.models_mt_light
                        }), select = {
                            if (!tools.useLocalModel(null, model, device)) unavailable()
                        }, benchmark = { test = BenchmarkInventory(tools).translation(model) }, deviceChoice = {
                            DeviceChoice(tools, model.component, device) {
                                if (!tools.useLocalModel(null, model, it)) unavailable()
                            }
                        }, removalBlocked = selected && tools.chat.translate)
                }
                if (offline.devices.size > 1) item("footnote") { Intro(stringResource(R.string.models_device_info)) }
            }
            ModelSection.BODY -> {
                item("body-info") {
                    Intro(stringResource(if (activity.ui.active) R.string.models_tracking else R.string.models_storage))
                }
                fun selectTracking(pose: PoseModels?, enhanced: Boolean = false): (() -> Unit)? {
                    if (activity.ui.active) return null
                    return {
                        val ready = if (pose == null) activity.models.faceReady(enhanced, activity.ui.faceDevices) else activity.models.ready(pose)
                        if (!ready || activity.ui.active) unavailable()
                        else {
                            activity.setFaceMode(pose == null)
                            if (pose != null) activity.selectModel(pose) else activity.selectFaceModel(enhanced)
                            dismiss()
                        }
                    }
                }
                fun faceCards() {
                    for (enhanced in listOf(activity.ui.enhancedFace, !activity.ui.enhancedFace)) {
                        val id = if (enhanced) GLR_MODEL else FACE_MODEL
                        val selected = activity.ui.faceMode && activity.ui.enhancedFace == enhanced
                        item(id) {
                            ComponentCard(library, id, Glyph.Camera, stringResource(
                                if (enhanced) R.string.face_glr_summary else R.string.face_model_summary),
                                request, selected = selected, deviceChoice = {
                                    FaceDeviceButtons(tools, enhanced, Modifier.padding(top = 10.dp))
                                },
                                inUse = activity.ui.faceMode && activity.ui.cameraOpen && (selected || !enhanced),
                                select = selectTracking(null, enhanced))
                        }
                    }
                }
                if (activity.ui.faceMode) faceCards()
                items(PoseModels.values().toList(), key = { it.componentId }) { pose ->
                    val selected = !activity.ui.faceMode && activity.ui.model == pose
                    ComponentCard(library, pose.componentId, Glyph.Body, notice(pose.description),
                        request, selected = selected, extra = notice(pose.hardwareNotice),
                        inUse = selected && activity.ui.cameraOpen, benchmark = { test = TrackingTest(pose) },
                        select = selectTracking(pose))
                }
                if (!activity.ui.faceMode) faceCards()
            }
            ModelSection.RUNTIMES -> {
                item("runtime-info") { Intro(stringResource(R.string.models_usage_note)) }
                items(library.runtimes, key = { it.id }) { runtime ->
                    val npu = runtime.id == offline.npuDownloadId
                    ComponentCard(library, runtime.id, if (npu) Glyph.Bolt else Glyph.Models,
                        if (npu) runtime.version else "v" + runtime.version.replace("-", " · EP "), request,
                        extra = if (npu) stringResource(R.string.models_npu_about) else "",
                        removalBlocked = tools.npuRuntimeInUse(runtime.id))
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
private fun ComponentCard(
    library: ComponentLibrary, id: String, icon: Glyph, description: String,
    request: (ModelRequest) -> Unit, selected: Boolean = false, inUse: Boolean = false,
    extra: String = "", select: (() -> Unit)? = null,
    benchmark: (() -> Unit)? = null, deviceChoice: (@Composable () -> Unit)? = null, removalBlocked: Boolean = false,
) {
    val spec = library.catalog[id]
    val state = library[id]
    val colors = MaterialTheme.colorScheme
    val current = selected && state.ready
    val localEngines = if (!state.ready && library.engineArchive?.url == null)
        library.missingEngines(listOf(id)) else emptyList()
    val remaining = (state.remaining - localEngines.sumOf(library::remainingFileBytes)).coerceAtLeast(0L)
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
                        val title = spec.title.removeSuffix(" · QNN HTP")
                        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Note(description)
                    }
                    if (!stacked) ComponentButton(library, id, selected, inUse, request, select, localEngines.isNotEmpty())
                }
                if (stacked) Box(Modifier.padding(top = 8.dp).align(Alignment.End)) {
                    ComponentButton(library, id, selected, inUse, request, select, localEngines.isNotEmpty())
                }
                val messages = buildList {
                    if (extra.isNotBlank()) add(extra)
                    if (state.canDownload && !state.resumable && remaining > 0)
                        add(stringResource(R.string.models_remaining, storageSize(remaining)))
                    if (state.canDownload && localEngines.isNotEmpty())
                        add(stringResource(R.string.models_archive_requires,
                            localEngines.joinToString(" · ") { library.catalog[it].title }))
                    if (!state.ready && spec.requires.isNotEmpty()) {
                        val dependencies = library.catalog.plan(id).dropLast(1).filterNot { it in localEngines || library[it].installed }
                        if (dependencies.isNotEmpty()) add(stringResource(R.string.models_dependencies,
                            dependencies.joinToString(" · ") { library.catalog[it].title }))
                    }
                    if (state.requiredBy.isNotEmpty())
                        add(stringResource(R.string.models_dependents, state.requiredBy))
                }
                if (messages.isNotEmpty() || state.busy || state.resumable || state.error.isNotBlank()) {
                    Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (message in messages) Note(message)
                        if (state.busy || state.resumable && state.canDownload) ComponentProgress(state, remaining)
                        StatusNote(state.error, error = true)
                    }
                }
                if (current) deviceChoice?.invoke()
                Spacer(Modifier.height(6.dp))
                val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "File details")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .heightIn(min = if (LocalDevice.current.headset) 49.dp else 44.dp).padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (expanded) stringResource(R.string.models_hide) else label, Modifier.weight(1f, fill = false),
                            color = colors.primary, style = MaterialTheme.typography.labelMedium)
                        Symbol(Glyph.Down, Modifier.rotate(rotation), size = 16.dp, tint = colors.primary)
                    }
                    if ((current && inUse || removalBlocked) && state.removable) Note(stringResource(R.string.status_in_use))
                    if (state.ready && benchmark != null) {
                        TextButton(onClick = benchmark, contentPadding = PaddingValues(horizontal = 10.dp)) {
                            Symbol(Glyph.Chart, size = 16.dp)
                            Spacer(Modifier.width(5.dp))
                            Text(stringResource(R.string.bench_short), style = MaterialTheme.typography.labelLarge)
                        }
                    }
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
                            if (state.removable && !inUse && !removalBlocked) TextButton(onClick = { request(ModelRequest(id, ModelAction.REMOVE)) }) {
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
private fun DeviceChoice(
    tools: PocketSession, id: String, current: GgufDevice, select: (GgufDevice) -> Unit,
) {
    val models = tools.offline
    if (models.devices.size <= 1) return
    Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        GgufDeviceButtons(tools, current, !models.offlineBenchmarkBlocked, select = select)
        when {
            models.checkingModel == id -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        Note(if (models.cancellingCheck) stringResource(R.string.models_device_canceling)
                            else stringResource(R.string.models_device_checking, models.checkDevice.label))
                    }
                    CompactAction(stringResource(R.string.action_cancel), enabled = !models.cancellingCheck,
                        onClick = models::cancelCheck)
                }
            }
            models.failedModel == id -> Note(stringResource(R.string.models_device_failed,
                models.checkDevice.label, current.label), error = true)
            current == GgufDevice.VULKAN -> Note(stringResource(R.string.models_device_gpu))
            current == GgufDevice.HEXAGON -> Note(listOfNotNull(models.hexagonLabel,
                if (!models.recommendNpu) stringResource(R.string.models_unverified) else null).joinToString(" · "))
            models.recommendNpu && models.npuReady -> Note(stringResource(R.string.models_device_recommend, models.hexagonLabel))
        }
        NpuDownloadStatus(tools)
    }
}

@Composable
private fun ComponentButton(
    library: ComponentLibrary, id: String, selected: Boolean, inUse: Boolean,
    request: (ModelRequest) -> Unit, select: (() -> Unit)?, needsFile: Boolean,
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
                needsFile && library.catalog[id].kind == Kind.RUNTIME -> R.string.models_archive_import
                needsFile -> R.string.models_prepare_button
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
internal fun ComponentProgress(state: ComponentState, remaining: Long) {
    val fraction = (state.bytes.toFloat() / state.total.coerceAtLeast(1L)).coerceIn(0f, if (state.ready) 1f else .99f)
    val animated by animateFloatAsState(fraction, tween(160), label = "download")
    LinearProgressIndicator({ animated }, Modifier.fillMaxWidth())
    val status = when (state.phase) {
        Phase.MISSING -> stringResource(R.string.models_paused)
        Phase.VERIFYING -> stringResource(R.string.status_checking)
        else -> notice(state.detail)
    }
    Note(listOfNotNull(status.ifBlank { null }, "${(fraction * 100).toInt()}%",
        if (remaining > 0) stringResource(R.string.models_remaining, storageSize(remaining)) else null,
        if (state.speed > 0 && state.phase == Phase.DOWNLOADING) storageSize(state.speed) + "/s" else null)
        .joinToString(" · "))
}
