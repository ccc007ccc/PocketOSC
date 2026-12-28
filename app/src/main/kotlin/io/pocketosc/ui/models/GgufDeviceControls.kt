package io.pocketosc.ui.models

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.components.Phase
import io.pocketosc.translation.GgufDevice
import io.pocketosc.ui.*

/** Both the persistent model picker and a one-off benchmark request the same add-on.
 * Installing it never selects a device, starts a test or changes a saved route. */
@Composable
internal fun GgufDeviceButtons(
    tools: PocketSession, current: GgufDevice, enabled: Boolean, modifier: Modifier = Modifier,
    task: String? = null, select: (GgufDevice) -> Unit,
) {
    val models = tools.offline
    val request = LocalModelRequest.current
    val addon = models.npuDownloadId?.takeUnless { models.npuReady }
    Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (device in models.devices) {
            val control = Modifier.weight(1f).semantics {
                if (task != null) contentDescription = "$task · ${device.label}"
            }
            if (device == GgufDevice.HEXAGON && addon != null) {
                val state = tools.components[addon]
                val status = stringResource(if (state.busy) R.string.models_fetching else R.string.models_need_download)
                CompactChoice(false, control.semantics { stateDescription = status },
                    enabled = enabled && state.canDownload, onClick = { request(ModelRequest(addon, ModelAction.DOWNLOAD)) }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Symbol(Glyph.Download, size = 14.dp)
                        Text(device.label, maxLines = 1)
                    }
                }
            } else CompactChoice(device.label, device == current, control, enabled) {
                if (current != device) select(device)
            }
        }
    }
}

/** One progress display per benchmark, including when both stages use GGUF. */
@Composable
internal fun NpuDownloadStatus(tools: PocketSession, modifier: Modifier = Modifier) {
    val id = tools.offline.npuDownloadId ?: return
    val library = tools.components
    val state = library[id]
    if (state.ready) return
    val request = LocalModelRequest.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            state.phase == Phase.CHECKING -> Note(stringResource(R.string.status_checking))
            state.phase == Phase.REMOVING -> Note(stringResource(R.string.models_removing))
            state.phase == Phase.UNSUPPORTED -> Note(stringResource(R.string.models_incompatible))
            state.busy || state.resumable || state.error.isNotEmpty() -> {
                Note(library.catalog[id].title)
                if (state.busy || state.resumable) ComponentProgress(state, state.remaining)
                StatusNote(state.error, error = true)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    if (state.canPause) {
                        TextButton(onClick = { request(ModelRequest(id, ModelAction.CANCEL)) }) {
                            Text(stringResource(R.string.models_cancel), color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(onClick = { library.pause(id) }) { Text(stringResource(R.string.models_pause)) }
                    } else if (state.canDownload) {
                        CompactAction(stringResource(if (state.error.isEmpty()) R.string.models_resume else R.string.action_retry)) {
                            request(ModelRequest(id, ModelAction.DOWNLOAD))
                        }
                    }
                }
            }
            else -> Note(stringResource(R.string.models_npu_download, storageSize(state.remaining)))
        }
    }
}
