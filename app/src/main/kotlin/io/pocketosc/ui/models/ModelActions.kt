package io.pocketosc.ui.models

import android.widget.Toast
import androidx.compose.runtime.*
import io.pocketosc.MainActivity
import io.pocketosc.R
import io.pocketosc.components.Kind
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.componentId
import io.pocketosc.ui.networkAction
import io.pocketosc.translation.ModelPair
import java.util.Locale
import kotlinx.coroutines.launch

internal fun storageSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0)
    bytes >= 1L shl 20 -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
    bytes >= 1024 -> String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0)
    else -> "$bytes B"
}

internal enum class ModelAction { DOWNLOAD, PACK, CANCEL, REMOVE }
internal data class ModelRequest(val ids: List<String>, val action: ModelAction, val pair: ModelPair? = null) {
    constructor(id: String, action: ModelAction) : this(listOf(id), action)
}

/** Own a single confirmation independently of the visible category and its list. */
@Composable
internal fun rememberModelAction(activity: MainActivity): (ModelRequest) -> Unit {
    val tools = activity.tools
    val library = tools.components
    val session = tools.offline
    val notify = networkAction(activity, localNetwork = false)
    val scope = rememberCoroutineScope()
    var request by remember { mutableStateOf<ModelRequest?>(null) }
    var removing by remember { mutableStateOf(false) }
    fun unavailable() = Toast.makeText(activity, R.string.models_changed, Toast.LENGTH_SHORT).show()
    request?.let { operation ->
        val id = operation.ids.first()
        ConfirmModelAction(tools, operation, removing, { if (!removing) request = null }) {
            when (operation.action) {
                ModelAction.DOWNLOAD, ModelAction.PACK -> {
                    request = null
                    notify {
                        if (operation.action == ModelAction.PACK && tools.captionPack(operation.pair) != operation.ids ||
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
    return { if (!removing && request == null) request = it }
}
