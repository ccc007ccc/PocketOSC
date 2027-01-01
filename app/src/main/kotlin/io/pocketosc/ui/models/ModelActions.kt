package io.pocketosc.ui.models

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import io.pocketosc.MainActivity
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.components.Kind
import io.pocketosc.components.acceptsProgress
import io.pocketosc.pose.FACE_MODEL
import io.pocketosc.pose.GLR_MODEL
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.componentId
import io.pocketosc.translation.ModelPair
import io.pocketosc.translation.SpeechBackend
import io.pocketosc.translation.TextModel
import io.pocketosc.ui.LocalOpenModels
import io.pocketosc.ui.ModelSection
import io.pocketosc.ui.networkAction
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun storageSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0)
    bytes >= 1L shl 20 -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
    bytes >= 1024 -> String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0)
    else -> "$bytes B"
}

internal enum class ModelAction { DOWNLOAD, PACK, CANCEL, REMOVE }

/** Only offer the files needed for the feature the user just chose. */
internal enum class ModelFeature(val title: Int) {
    SPEECH(R.string.warm_asr), TEXT(R.string.warm_mt), CAPTIONS(R.string.heading_voice);

    fun missing(tools: PocketSession): List<String> {
        if (tools.offline.switching) return emptyList()
        if (this == CAPTIONS) return tools.captionPack()
        val speech = this == SPEECH
        if (!tools.routes.local(speech)) return emptyList()
        val id = if (speech) tools.speechBackend.component else tools.offline.textModel.component
        return if (tools.components[id].canDownload) listOf(id) else emptyList()
    }
}

internal data class ModelRequest(val ids: List<String>, val action: ModelAction, val pair: ModelPair? = null,
                                 val feature: ModelFeature? = null) {
    constructor(id: String, action: ModelAction) : this(listOf(id), action)

    val installing get() = action == ModelAction.DOWNLOAD || action == ModelAction.PACK

    fun missingFiles(tools: PocketSession) = tools.components.pendingPlan(ids).keys.toList()

    fun valid(tools: PocketSession): Boolean = when (action) {
        ModelAction.PACK -> ids == tools.captionPack(pair)
        ModelAction.DOWNLOAD -> if (feature != null) ids == feature.missing(tools)
            else ids.all { tools.components[it].canDownload }
        ModelAction.CANCEL -> tools.components[ids.first()].canPause
        ModelAction.REMOVE -> tools.components[ids.first()].removable && !tools.npuRuntimeInUse(ids.first())
    }
}

internal val LocalModelRequest = staticCompositionLocalOf<(ModelRequest) -> Unit> {
    error("Model requests must belong to the toolbox window")
}

@Composable
internal fun setupModels(tools: PocketSession, feature: ModelFeature, close: () -> Unit = {}): () -> Unit {
    val request = LocalModelRequest.current
    val models = LocalOpenModels.current
    return {
        close()
        val ids = feature.missing(tools)
        if (ids.isEmpty()) models(ModelSection.VOICE)
        else request(ModelRequest(ids, ModelAction.DOWNLOAD, feature = feature))
    }
}

/** Keep the file picker and its original selection alive across rotation, even if a
 * page has left the pager. The URI itself is used once and is never persisted. */
internal class ModelDialogs(initial: ModelRequest? = null) {
    var current by mutableStateOf(initial)
    val request: (ModelRequest) -> Unit = { if (current == null) current = it }
}

private val dialogSaver = listSaver<ModelDialogs, String>(
    save = { state ->
        val item = state.current
        if (item == null || !item.installing) emptyList()
        else listOf(item.action.name, item.feature?.name.orEmpty(), item.pair?.speech?.name.orEmpty(),
            item.pair?.text?.name.orEmpty()) + item.ids
    },
    restore = { values ->
        val pair = if (values[2].isBlank()) null else ModelPair(SpeechBackend.valueOf(values[2]), TextModel.valueOf(values[3]))
        ModelDialogs(ModelRequest(values.drop(4), ModelAction.valueOf(values[0]), pair,
            values[1].takeIf(String::isNotEmpty)?.let(ModelFeature::valueOf)))
    }
)

@Composable
internal fun rememberModelDialogs() = rememberSaveable(saver = dialogSaver) { ModelDialogs() }

@Composable
internal fun ModelActionHost(activity: MainActivity, dialogs: ModelDialogs) {
    val tools = activity.tools
    val library = tools.components
    val session = tools.offline
    val notify = networkAction(activity, localNetwork = false)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    // Keep only IDs and byte counts while DocumentsUI owns the window, never its URI.
    var picking by rememberSaveable { mutableStateOf<Map<String, Long>?>(null) }
    var error by remember(dialogs.current) { mutableIntStateOf(0) }
    fun unavailable() = Toast.makeText(activity, R.string.models_changed, Toast.LENGTH_SHORT).show()
    fun install(operation: ModelRequest, file: Uri?, confirmed: Map<String, Long>) {
        if (busy || dialogs.current != operation || !operation.installing) return
        val engines = if (file == null) emptyList() else library.missingEngines(operation.ids)
        val network = confirmed.keys.any { it !in engines }
        val start: () -> Unit = {
            if (!busy && dialogs.current == operation) {
                // A provider or dependency may have changed while DocumentsUI or
                // the notification permission prompt had focus. Never add a new
                // download or replace partial bytes the user expected to reuse.
                if (!operation.valid(tools) || !confirmed.acceptsProgress(library.pendingPlan(operation.ids)) ||
                    (file != null && engines.isEmpty())) {
                    dialogs.current = null
                    unavailable()
                } else if (file == null) {
                    dialogs.current = null
                    if (!library.downloadAll(operation.ids)) unavailable()
                } else {
                    busy = true
                    error = 0
                    scope.launch {
                        try {
                            if (!library.installWithEngineFile(operation.ids, file)) unavailable()
                            dialogs.current = null
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            error = R.string.models_archive_invalid
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        }
        if (network) notify(start) else start()
    }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        val confirmed = picking
        picking = null
        if (uri != null && confirmed != null) dialogs.current?.let { install(it, uri, confirmed) }
    }
    val operation = dialogs.current ?: return
    val id = operation.ids.first()
    ConfirmModelAction(tools, operation, busy, error, dismiss = { if (!busy) dialogs.current = null },
        pickFile = { confirmed ->
            error = 0
            picking = confirmed
            try {
                // Some Android document providers identify ZIPs as generic binary files.
                picker.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                picking = null
                error = R.string.models_archive_picker_missing
            } catch (_: SecurityException) {
                picking = null
                error = R.string.models_archive_picker_missing
            }
        }) { confirmed ->
        when (operation.action) {
            ModelAction.DOWNLOAD, ModelAction.PACK -> install(operation, null, confirmed)
            ModelAction.CANCEL -> {
                dialogs.current = null
                if (!library.cancel(id)) unavailable()
            }
            ModelAction.REMOVE -> {
                val model = PoseModels.values().find { it.componentId == id }
                if (model != null || id == FACE_MODEL || id == GLR_MODEL || library.catalog[id].kind == Kind.RUNTIME) {
                    dialogs.current = null
                    if (!operation.valid(tools) || activity.ui.cameraOpen &&
                        id in library.catalog.plan(activity.ui.cameraModel) ||
                        !library.remove(id))
                        unavailable()
                } else {
                    busy = true
                    scope.launch {
                        try { if (!session.removeOfflineModel(id)) unavailable() }
                        finally { busy = false; dialogs.current = null }
                    }
                }
            }
        }
    }
}
