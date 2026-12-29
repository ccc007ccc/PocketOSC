package io.pocketosc.ui.models

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.translation.WarmState
import io.pocketosc.ui.ActionRow
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.Group
import io.pocketosc.ui.LocalOpenModels
import io.pocketosc.ui.ModelSection
import io.pocketosc.ui.Note
import io.pocketosc.ui.RowDivider
import io.pocketosc.ui.ToggleRow

@Composable
internal fun OfflineWarmupSettings(tools: PocketSession, close: () -> Unit) {
    Note(stringResource(R.string.warm_help))
    for (speech in listOf(true, false)) {
        val models = tools.offline
        val online = tools.routes.forTask(speech) != null
        val automatic = models.autoWarm(speech)
        val state by models.warmState(speech).collectAsState()
        val installed = if (speech) models.backendReady(models.speechBackend) else models.textReady(models.textModel)
        val busy = state == WarmState.LOADING || state == WarmState.WARMING
        val open = LocalOpenModels.current
        val status = stringResource(when {
            models.switching -> R.string.models_switching
            !installed -> R.string.bench_missing
            state == WarmState.LOADING -> R.string.status_loading
            state == WarmState.WARMING -> R.string.warm_running
            state == WarmState.READY -> R.string.warm_ready
            state == WarmState.FAILED -> R.string.warm_failed
            automatic -> R.string.warm_pending
            else -> R.string.warm_cold
        })
        Group {
            ActionRow(stringResource(if (speech) R.string.warm_asr else R.string.warm_mt),
                icon = if (speech) Glyph.Mic else Glyph.Translate,
                value = taskLabel(tools, speech))
            RowDivider()
            if (tools.routes.peer(speech) != null) {
                Box(Modifier.padding(15.dp)) { Note(stringResource(R.string.sharing_warm)) }
                return@Group
            }
            if (online) {
                Box(Modifier.padding(15.dp)) { Note(stringResource(R.string.models_no_warm)) }
                return@Group
            }
            ToggleRow(stringResource(R.string.warm_auto), automatic, status) {
                models.setAutoWarm(speech, it)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!installed || !automatic || state == WarmState.FAILED) {
                TextButton(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp), enabled = !installed ||
                    models.canWarm(speech), onClick = {
                    if (!installed) { close(); open(ModelSection.VOICE) }
                    else models.warmManually(speech)
                }) {
                    Text(stringResource(when {
                        !installed -> R.string.models_center
                        state == WarmState.FAILED -> R.string.action_retry
                        else -> R.string.warm_button
                    }), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
