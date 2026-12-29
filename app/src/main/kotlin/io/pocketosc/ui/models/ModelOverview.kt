package io.pocketosc.ui.models

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.online.model
import io.pocketosc.ui.*

/** Keep both active tasks visible even when the second set of weights is several screens down. */
@Composable
internal fun CaptionPack(tools: PocketSession, request: (ModelRequest) -> Unit, processing: () -> Unit,
                         jump: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val missing = tools.captionPack()
    Column(Modifier.fillMaxWidth().background(colors.primaryContainer.copy(alpha = if (LocalGlassPanel.current) .80f else 1f),
        RoundedCornerShape(23.dp)).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.models_routes), Modifier.padding(horizontal = 4.dp, vertical = 3.dp)
            .semantics { heading() }, color = colors.onPrimaryContainer,
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        val extensions = LocalOpenExtensions.current
        ActiveTasks(tools) { speech ->
            when {
                tools.routes.extension(speech) != null -> extensions()
                tools.routes.local(speech) -> jump(speech)
                else -> processing()
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 5.dp).clip(RoundedCornerShape(15.dp))
            .background(colors.surface.copy(alpha = if (LocalGlassPanel.current) .8f else 1f))
            .clickable(role = Role.Button, onClick = processing)
            .heightIn(min = if (LocalDevice.current.headset) 54.dp else 44.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Symbol(Glyph.Web, size = 18.dp, tint = colors.primary)
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.models_processing), color = colors.onSurface,
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.models_online_service), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            Symbol(Glyph.Chevron, size = 15.dp, tint = colors.primary)
        }
        TextButton(onClick = extensions, modifier = Modifier.fillMaxWidth()) {
            Symbol(Glyph.Link, size = 18.dp)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.extensions_center))
        }
        if (missing.isNotEmpty()) {
            Box(Modifier.padding(horizontal = 4.dp, vertical = 9.dp)) {
                Note(stringResource(R.string.models_local_help))
            }
            PrimaryAction(stringResource(R.string.models_pack_install), icon = Glyph.Download) {
                request(ModelRequest(missing, ModelAction.PACK))
            }
        }
    }
}

internal fun PocketSession.modelName(id: String) = components.catalog[id].title.removeSuffix(" · QNN HTP")

/** The model center lets users jump to either task. The account setup sheet shows the same pair read-only. */
@Composable
internal fun ActiveTasks(tools: PocketSession, select: ((Boolean) -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val models = tools.offline
    val color = if (select == null) colors.onSurface else colors.onPrimaryContainer
    for (asr in listOf(true, false)) {
        val extension = tools.routes.extension(asr)
        val profile = tools.routes.forTask(asr)
        val peer = tools.routes.peer(asr)
        val label = stringResource(if (asr) R.string.warm_asr else R.string.warm_mt)
        val id = if (asr) models.speechBackend.component else models.textModel.component
        val ready = if (asr) tools.dictationReady else tools.translationModelReady
        val engine = when {
            extension != null -> stringResource(R.string.extensions_center)
            peer != null -> stringResource(R.string.sharing_title)
            profile != null -> providerTitle(profile.provider)
            asr && models.speechBackend.qnn -> "NPU · QNN"
            asr && models.speechBackend.gguf -> models.speechDevice.label + " · GGUF"
            asr -> models.speechDevice.label
            else -> models.textDevice.label
        }
        val name = if (extension != null) taskLabel(tools, asr)
            else if (peer != null && !ready) stringResource(R.string.sharing_lost)
            else peer?.offer?.label(asr) ?: profile?.model(asr) ?: tools.modelName(id)
        val action = if (select == null) Modifier else Modifier.clickable(role = Role.Button) { select(asr) }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).then(action)
            .heightIn(min = if (LocalDevice.current.headset) 55.dp else 49.dp)
            .padding(horizontal = if (select == null) 14.dp else 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Symbol(if (asr) Glyph.Mic else Glyph.Translate, size = 19.dp, tint = colors.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("$label · $engine", style = MaterialTheme.typography.labelSmall,
                    color = color.copy(alpha = .78f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(name, style = MaterialTheme.typography.bodyMedium, color = color,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            when {
                extension != null -> Symbol(Glyph.Link, description = stringResource(R.string.extensions_center),
                    size = 16.dp, tint = if (ready) colors.primary else colors.error)
                peer != null -> Symbol(Glyph.Radio, description = stringResource(R.string.sharing_title),
                    size = 16.dp, tint = if (ready) colors.primary else colors.error)
                profile != null -> Symbol(Glyph.Web, description = stringResource(R.string.models_remote),
                    size = 16.dp, tint = colors.primary)
                ready -> Symbol(Glyph.Check, description = stringResource(R.string.status_ready),
                    size = 16.dp, tint = colors.primary)
                tools.components[id].canDownload -> Symbol(Glyph.Download,
                    description = stringResource(R.string.models_need_download), size = 16.dp, tint = colors.primary)
            }
            if (select != null) Symbol(Glyph.Chevron, size = 15.dp, tint = color.copy(alpha = .60f))
        }
        if (asr) HorizontalDivider(Modifier.padding(start = if (select == null) 43.dp else 33.dp),
            color = color.copy(alpha = .10f), thickness = .6.dp)
    }
}

@Composable
internal fun ModelPresets(tools: PocketSession, request: (ModelRequest) -> Unit, close: () -> Unit) {
    val models = tools.offline
    val context = LocalContext.current
    val options = listOf(models.suggested, models.compact).distinct().filter { models.backendSupported(it.speech) }
    if (options.isEmpty()) return
    SectionTitle(stringResource(R.string.models_choose_local))
    if (options.size > 1) Note(stringResource(R.string.models_preset_help))
    Group {
        for ((index, pair) in options.withIndex()) {
            if (index > 0) RowDivider()
            val ready = pair.ids.all { tools.components[it].ready }
            val missing = tools.captionPack(pair)
            val current = ready && !tools.routes.external && pair.speech == models.speechBackend &&
                pair.text == models.textModel
            val title = stringResource(if (pair == models.compact) R.string.models_preset_light else R.string.models_preset_suggest)
            val size = storageSize(pair.ids.sumOf { tools.components.catalog[it].installedBytes })
            Column(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Note(stringResource(R.string.models_pair_size, size))
                    }
                    if (current) StatusPill(stringResource(R.string.models_selected))
                    else CompactAction(stringResource(when {
                        ready -> R.string.models_choose
                        tools.components.engineArchive?.url == null &&
                            tools.components.missingEngines(missing).isNotEmpty() -> R.string.models_prepare_button
                        else -> R.string.models_download
                    }),
                        enabled = if (ready) tools.routes.editable else missing.isNotEmpty()) {
                        if (ready) {
                            if (tools.routes.editable && models.selectPair(pair, tools.routes::clear)) {
                                close()
                            } else Toast.makeText(context, R.string.models_changed, Toast.LENGTH_SHORT).show()
                        } else if (missing.isNotEmpty()) {
                            close()
                            request(ModelRequest(missing, ModelAction.PACK, pair))
                        }
                    }
                }
                val device = if (pair.speech.qnn) "NPU" else models.preferredDevice(pair.speech).label
                PresetModel(Glyph.Mic, tools.modelName(pair.speech.component) + " · " + device)
                PresetModel(Glyph.Translate, tools.modelName(pair.text.component) + " · " + models.preferredDevice(pair.text).label)
            }
        }
    }
    Note(stringResource(R.string.models_download_only))
}

@Composable
private fun PresetModel(icon: Glyph, name: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Symbol(icon, size = 15.dp, tint = MaterialTheme.colorScheme.primary)
        Note(name)
    }
}
