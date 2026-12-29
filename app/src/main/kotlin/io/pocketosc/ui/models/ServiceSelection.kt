package io.pocketosc.ui.models

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.online.OnlineProfile
import io.pocketosc.online.model
import io.pocketosc.ui.*

/** The account list never activates a provider. Consent is scoped to a single task and profile. */
@Composable
internal fun ServiceSelection(tools: PocketSession, request: (ModelRequest) -> Unit, close: () -> Unit) {
    val routes = tools.routes
    val context = LocalContext.current
    var lan by remember { mutableStateOf(false) }
    var accounts by remember { mutableStateOf(false) }
    var pending by remember(routes.accountsRevision) { mutableStateOf<Pair<Boolean, OnlineProfile>?>(null) }
    fun choose(speech: Boolean, profile: OnlineProfile?) {
        if (!routes.select(speech, profile) && !routes.storageFailure && !tools.extensionRoutes.storageFailure) {
            Toast.makeText(context, R.string.models_changed, Toast.LENGTH_SHORT).show()
        }
    }

    val speechProfiles = remember(routes, routes.accountsRevision) { routes.available(true) }
    val textProfiles = remember(routes, routes.accountsRevision) { routes.available(false) }
    PocketSheet(stringResource(R.string.models_processing), close) {
        Note(stringResource(R.string.models_route_help))
        Group {
            SharingRow(tools) { lan = true }
            RowDivider(true)
            ActionRow(stringResource(R.string.online_accounts), icon = Glyph.Web,
                subtitle = stringResource(R.string.models_account_help), onClick = { accounts = true })
        }
        if (!routes.editable) Note(stringResource(R.string.sharing_busy), error = true)
        if (speechProfiles.isEmpty() && textProfiles.isEmpty() && !routes.external && tools.sharing.client == null) {
            Group { ActiveTasks(tools) }
        } else {
            for (speech in listOf(true, false)) {
                val current = routes.forTask(speech)
                val profiles = if (speech) speechProfiles else textProfiles
                val id = if (speech) tools.offline.speechBackend.component else tools.offline.textModel.component
                val local = tools.localTaskLabel(speech) + if (tools.components[id].canDownload)
                    " · " + stringResource(R.string.models_need_download) else ""
                SectionTitle(stringResource(if (speech) R.string.warm_asr else R.string.warm_mt))
                Group(Modifier.selectableGroup()) {
                    ServiceOption(stringResource(R.string.models_local), local, routes.local(speech),
                        routes.editable) { choose(speech, null) }
                    val guest = tools.sharing.client?.peer
                    val selected = routes.peer(speech)
                    if (guest?.offer?.available(speech) == true || selected != null) {
                        RowDivider()
                        val connected = guest != null && guest === selected
                        val detail = if (selected != null && !connected) stringResource(R.string.sharing_lost)
                            else guest?.offer?.label(speech).orEmpty()
                        ServiceOption(stringResource(R.string.sharing_title), detail, connected,
                            routes.editable) { lan = true }
                    }
                    for (profile in profiles) {
                        RowDivider()
                        ServiceOption(providerTitle(profile.provider), profile.model(speech), profile == current,
                            routes.editable) { pending = speech to profile }
                    }
                }
            }
        }
        Note(stringResource(R.string.online_account_privacy))
        if (routes.external) {
            PrimaryAction(stringResource(R.string.models_switch_local), enabled = routes.editable, icon = Glyph.Models) {
                if (routes.editable) routes.clear()
            }
        }
        ModelPresets(tools, request, close)
    }
    if (lan) SharedModels(tools) { lan = false }
    if (accounts) OnlineAccounts(routes.accounts, routes.editable, routes::accountChanged) { accounts = false }
    pending?.let { (speech, profile) ->
        val dismiss = { pending = null }
        PocketAlert(onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.models_consent_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(providerTitle(profile.provider), fontWeight = FontWeight.SemiBold)
                    Text(profile.model(speech), style = MaterialTheme.typography.bodyMedium)
                    Note(profile.baseUrl)
                    Text(stringResource(if (speech) R.string.models_send_speech else R.string.models_send_text,
                        providerTitle(profile.provider)), style = MaterialTheme.typography.bodyMedium)
                    Note(stringResource(R.string.models_retry_cost))
                    Note(stringResource(R.string.models_remember))
                }
            }, confirmButton = {
                TextButton(enabled = routes.editable, onClick = { choose(speech, profile); dismiss() }) {
                    Text(stringResource(R.string.models_consent))
                }
            }, dismissButton = {
                TextButton(onClick = dismiss) { Text(stringResource(R.string.action_cancel)) }
            })
    }
}

@Composable
private fun ServiceOption(title: String, detail: String, selected: Boolean, enabled: Boolean, select: () -> Unit) {
    ActionRow(title, Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton) {
        if (!selected) select()
    }, subtitle = detail, enabled = enabled) {
        RadioButton(selected, onClick = null, enabled = enabled)
    }
}

private fun PocketSession.localTaskLabel(speech: Boolean): String {
    val id = if (speech) offline.speechBackend.component else offline.textModel.component
    val label = if (speech) offline.speechLabel else offline.textLabel
    return modelName(id) + " · " + label.substringBefore(" · ")
}

@Composable
internal fun taskLabel(tools: PocketSession, speech: Boolean): String {
    tools.routes.extension(speech)?.let { choice ->
        val name = choice.record?.manifest?.name ?: stringResource(R.string.extensions_center)
        return if (if (speech) tools.dictationReady else tools.translationModelReady) name
            else name + " · " + stringResource(R.string.extensions_status_unavailable)
    }
    tools.routes.peer(speech)?.let { peer ->
        return if (tools.sharing.client?.peer === peer) stringResource(R.string.sharing_title) + " · " + peer.offer.label(speech)
            else stringResource(R.string.sharing_lost)
    }
    val cloud = tools.routes.forTask(speech)
    return if (cloud != null) providerTitle(cloud.provider) else tools.localTaskLabel(speech)
}

@Composable
internal fun CloudNotice(tools: PocketSession, speech: Boolean, translation: Boolean) {
    for (asr in listOf(true, false)) {
        if ((if (asr) speech else translation) && tools.routes.extension(asr) != null) {
            Note(stringResource(R.string.extensions_center) + " · " + taskLabel(tools, asr))
        }
    }
    if (speech && tools.routes.lan(true)) Note(stringResource(R.string.sharing_dictation))
    if (translation && tools.routes.lan(false)) Note(stringResource(R.string.sharing_text))
    val labels = mutableListOf<String>()
    if (speech && tools.routes.cloud(true)) {
        labels += stringResource(R.string.warm_asr) + " · " + taskLabel(tools, true)
    }
    if (translation && tools.routes.cloud(false)) {
        labels += stringResource(R.string.warm_mt) + " · " + taskLabel(tools, false)
    }
    if (labels.isNotEmpty()) {
        Text(stringResource(R.string.models_remote) + " · " + labels.joinToString("  /  "),
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold)
    }
}
