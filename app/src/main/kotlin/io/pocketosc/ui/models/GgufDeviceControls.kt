package io.pocketosc.ui.models

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.components.Phase
import io.pocketosc.pose.FACE_MODEL
import io.pocketosc.pose.GLR_MODEL
import io.pocketosc.pose.FaceDevice
import io.pocketosc.solve.FaceCalibration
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
    ModelDeviceButtons(tools, models.devices, current, enabled, modifier, task, GgufDevice.HEXAGON,
        models.npuDownloadId?.takeUnless { models.npuReady }, { it.label }, select)
}

/** The face profile and the model center edit the same two preferences. */
@Composable
internal fun FaceDeviceButtons(tools: PocketSession, enhanced: Boolean, modifier: Modifier = Modifier) {
    val ui = tools.ui
    val enabled = !ui.active && !tools.benchmarkRunning && ui.neutral != FaceCalibration.State.SAMPLING
    val npu = enhanced && tools.models.glrNpu
    val addon = "qnn".takeIf { npu && !tools.models.glrNpuReady }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (model in if (enhanced) listOf(FACE_MODEL, GLR_MODEL) else listOf(FACE_MODEL)) {
            val detail = model == GLR_MODEL
            val name = if (detail) "GLR" else "Holistic"
            val current = if (detail) ui.faceDevices.glr else ui.faceDevices.holistic
            val choices = if (detail && npu) FaceDevice.entries else listOf(FaceDevice.CPU, FaceDevice.GPU)
            @Composable fun buttons(modifier: Modifier) {
                ModelDeviceButtons(tools, choices, current, enabled, modifier, name, FaceDevice.NPU,
                    addon, { it.name }) { tools.selectFaceDevice(model, it) }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth / LocalDensity.current.fontScale < 276.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(name, style = MaterialTheme.typography.labelLarge)
                        buttons(Modifier)
                    }
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.width(with(LocalDensity.current) { 72.dp * fontScale }),
                        style = MaterialTheme.typography.labelLarge)
                    buttons(Modifier.weight(1f))
                }
            }
        }
        if (addon != null) NpuDownloadStatus(tools, id = addon, showHint = false)
    }
}

@Composable
private fun <T> ModelDeviceButtons(
    tools: PocketSession, devices: List<T>, current: T, enabled: Boolean, modifier: Modifier,
    task: String?, npu: T, addon: String?, label: (T) -> String, select: (T) -> Unit,
) {
    val request = LocalModelRequest.current
    Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (device in devices) {
            val title = label(device)
            val control = Modifier.weight(1f).semantics {
                if (task != null) contentDescription = "$task · $title"
            }
            if (device == npu && addon != null) {
                val state = tools.components[addon]
                val status = stringResource(if (state.busy) R.string.models_fetching else R.string.models_need_download)
                CompactChoice(false, control.semantics { stateDescription = status },
                    enabled = enabled && state.canDownload, onClick = { request(ModelRequest(addon, ModelAction.DOWNLOAD)) }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Symbol(Glyph.Download, size = 14.dp)
                        Text(title, maxLines = 1)
                    }
                }
            } else CompactChoice(title, device == current, control, enabled) {
                if (current != device) select(device)
            }
        }
    }
}

/** One progress display per benchmark, including when both stages use GGUF. */
@Composable
internal fun NpuDownloadStatus(
    tools: PocketSession, modifier: Modifier = Modifier, id: String? = tools.offline.npuDownloadId,
    showHint: Boolean = true,
) {
    if (id == null) return
    val library = tools.components
    val state = library[id]
    if (state.ready || (!showHint && state.phase == Phase.MISSING && !state.resumable && state.error.isEmpty())) return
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
            showHint -> Note(stringResource(R.string.models_npu_download, storageSize(state.remaining)))
        }
    }
}
