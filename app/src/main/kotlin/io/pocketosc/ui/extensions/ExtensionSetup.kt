package io.pocketosc.ui.extensions

import android.text.format.Formatter
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.pocketosc.MainActivity
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.extension.cloud.Account
import io.pocketosc.extensions.*
import io.pocketosc.ui.*

@Composable
internal fun DeleteAction(title: String, detail: String, enabled: Boolean, remove: () -> Unit) {
    var confirm by remember(title) { mutableStateOf(false) }
    if (confirm) {
        ExtensionNotes { Note(detail) }
        ActionRow(stringResource(R.string.action_cancel), onClick = { confirm = false })
    }
    ActionRow(if (confirm) stringResource(R.string.action_delete) else title, icon = Glyph.Close,
        tint = MaterialTheme.colorScheme.error, enabled = enabled, onClick = {
            if (confirm) {
                confirm = false
                remove()
            } else confirm = true
        })
}

@Composable
internal fun ExtensionSetup(tools: PocketSession, state: ExtensionState, editable: Boolean) {
    val packages = tools.extensionPackages
    val installed = state.installed
    val record = installed.record
    when (installed.info.config) {
        is ProviderConfig.Dictionary -> Unit
        is ProviderConfig.Offline -> {
            val sharing = tools.extensionSharing
            val hosting = sharing.hosting == record.routeId
            val mutable = editable && !hosting
            var expanded by rememberSaveable(installed.id) { mutableStateOf(false) }
            val model = state.selected
            ActionRow(stringResource(R.string.extensions_models), value = model?.let { modelLanguage(it.language) }.orEmpty(),
                icon = Glyph.Settings, onClick = { expanded = !expanded })
            if (expanded || !state.ready) {
                for (pack in installed.info.packs) key(pack.folder) {
                    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
                        if (uri != null) packages.installModel(record, pack, uri)
                    }
                    val size = Formatter.formatFileSize(LocalContext.current, pack.size)
                    val present = pack in state.models
                    val selected = model == pack && state.ready
                    ActionRow(modelLanguage(pack.language), subtitle = pack.folder, enabled = mutable && !selected,
                        value = stringResource(when {
                            selected -> R.string.extensions_selected
                            present && state.runtime -> R.string.extensions_select_model
                            else -> R.string.models_download
                        }), onClick = { packages.installModel(record, pack) })
                    if (present) DeleteAction(
                        stringResource(R.string.extensions_delete_model, modelLanguage(pack.language)),
                        stringResource(R.string.models_remove_confirm, pack.folder), mutable
                    ) { packages.deleteModel(record, pack) }
                    else ActionRow(stringResource(R.string.extensions_import_model), value = size,
                        enabled = mutable, onClick = { packages.launchSystem { picker.launch(arrayOf("*/*")) } })
                }
                ExtensionNotes { Note(stringResource(R.string.extensions_model_help)) }
            }
            if (hosting) {
                ActionRow(stringResource(R.string.sharing_stop), icon = Glyph.Web,
                    subtitle = sharing.address.ifEmpty { stringResource(R.string.sharing_starting) },
                    onClick = { sharing.stop() })
                ExtensionNotes { Note(stringResource(R.string.extensions_share_open)) }
            } else if (packages.available(record)) {
                val access = networkAction(LocalActivity.current as MainActivity)
                ActionRow(stringResource(R.string.extensions_share), icon = Glyph.Web,
                    subtitle = stringResource(R.string.extensions_share_help), enabled = editable && !sharing.active,
                    onClick = { access.request(notifications = true) { sharing.start(packages, record) } })
            }
            if (sharing.failed == record.routeId) ExtensionNotes {
                Note(stringResource(R.string.sharing_network), error = true)
            }
        }
        else -> AccountForm(packages, state, editable)
    }
}

@Composable
private fun AccountForm(packages: ExtensionInstallations, state: ExtensionState, editable: Boolean) {
    val installed = state.installed
    val record = installed.record
    val baidu = installed.info.config is ProviderConfig.Baidu
    var editing by remember(installed.revision) { mutableStateOf(!state.account) }
    ActionRow(stringResource(R.string.extensions_account), icon = Glyph.Settings,
        value = stringResource(if (state.account) R.string.online_account_saved else R.string.extensions_setup),
        onClick = { editing = !editing })
    if (!editing) return
    // Keep credentials out of saved instance state, including when this card leaves the composition.
    var key by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var pro by remember { mutableStateOf(state.pro) }
    ExtensionNotes {
        Note(stringResource(R.string.online_account_key_note))
        Credential(if (baidu) "API Key" else "DeepL API Key", key, editable) { key = it }
        if (baidu) Credential("Secret Key", secret, editable) { secret = it }
        else Segments(listOf("DeepL API Free", "DeepL API Pro"), if (pro) 1 else 0, choose = { pro = it == 1 })
    }
    ActionRow(stringResource(R.string.action_save), enabled = editable && key.isNotEmpty() && (!baidu || secret.isNotEmpty()),
        onClick = {
            packages.account(record, Account(key, secret, pro))
            key = ""
            secret = ""
        })
    if (state.account) DeleteAction(stringResource(R.string.online_account_delete),
        stringResource(R.string.online_account_delete_detail, record.manifest.name), editable) { packages.account(record, null) }
}

@Composable
private fun Credential(label: String, value: String, enabled: Boolean, change: (String) -> Unit) {
    OutlinedTextField(value, { text ->
        val next = text.trim()
        if (next.length <= 1024 && next.all { it in '!'..'~' }) change(next)
    }, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true, label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
}
