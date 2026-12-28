package io.pocketosc.ui.models

import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import io.pocketosc.R
import io.pocketosc.online.*
import io.pocketosc.ui.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

@Composable
internal fun providerTitle(provider: OnlineProvider): String = when (provider) {
    OnlineProvider.DASHSCOPE -> stringResource(R.string.online_account_bj)
    OnlineProvider.DASHSCOPE_INTL -> stringResource(R.string.online_account_sg)
    OnlineProvider.SILICONFLOW -> stringResource(R.string.online_account_silicon)
    OnlineProvider.ZHIPU -> stringResource(R.string.online_account_zhipu)
    OnlineProvider.CUSTOM -> stringResource(R.string.online_account_custom)
    else -> provider.title
}

@Composable
internal fun onlineErrorText(error: OnlineError): String = stringResource(when (error) {
    OnlineError.HTTPS_REQUIRED -> R.string.online_error_https
    OnlineError.INVALID_BASE_URL -> R.string.online_error_address
    OnlineError.ENDPOINT_IN_BASE_URL -> R.string.online_error_endpoint
    OnlineError.INVALID_MODEL -> R.string.online_error_model
    OnlineError.KEY_REQUIRED -> R.string.online_error_key_required
    OnlineError.INVALID_KEY -> R.string.online_error_key_invalid
    OnlineError.STORAGE -> R.string.online_error_storage
    OnlineError.TLS -> R.string.online_error_tls
    OnlineError.NETWORK -> R.string.online_error_network
    OnlineError.TIMEOUT -> R.string.online_error_timeout
    OnlineError.REDIRECT -> R.string.online_error_redirect
    OnlineError.AUTH -> R.string.online_error_auth
    OnlineError.PAYMENT -> R.string.online_error_payment
    OnlineError.PARAMETERS -> R.string.online_error_parameters
    OnlineError.TOO_LARGE -> R.string.online_error_too_large
    OnlineError.RATE_LIMIT -> R.string.online_error_rate
    OnlineError.NOT_FOUND -> R.string.online_error_missing
    OnlineError.REJECTED -> R.string.online_error_rejected
    OnlineError.SERVER -> R.string.online_error_server
    OnlineError.UNEXPECTED_RESPONSE -> R.string.online_error_response
    OnlineError.INCOMPLETE -> R.string.online_error_incomplete
    OnlineError.NO_SPEECH -> R.string.online_error_no_speech
})

private enum class Confirmation { DISCARD, DELETE }

@Stable
private class AccountDraft(val initial: OnlineProfile, val saved: Boolean) {
    val provider = initial.provider
    // No rememberSaveable, Bundle, log or plaintext round trip through the profile.
    val key = TextFieldState()
    var profile by mutableStateOf(initial)
    var catalogs by mutableStateOf<Map<Boolean, List<String>>>(emptyMap())
    var lookupSpeech by mutableStateOf(false)
    var pickingSpeech by mutableStateOf<Boolean?>(null)
    var lookup by mutableStateOf<Job?>(null)
    var writing by mutableStateOf(false)
    var error by mutableStateOf<OnlineError?>(null)
    var confirmation by mutableStateOf<Confirmation?>(null)

    val changed get() = profile != initial || key.text.isNotEmpty()
    val sameAddress get() = try { profile.address() == initial.baseUrl } catch (_: OnlineException) { false }
    val hasSpeechPicker get() = profile.speechApi != SpeechApi.NONE && !provider.fixedSpeechModel
    fun catalog(speech: Boolean) = catalogs[provider.taskCatalogs && speech]

    fun change(value: OnlineProfile) {
        if (writing || lookup != null) return
        if (value.baseUrl != profile.baseUrl) {
            key.clearText()
            catalogs = emptyMap()
        }
        profile = value
        error = null
    }
}

@Composable
internal fun OnlineAccounts(
    models: OnlineModels,
    enabled: Boolean,
    onChanged: (OnlineProvider) -> Unit,
    close: () -> Unit,
) {
    var editing by remember { mutableStateOf<AccountDraft?>(null) }
    val list = rememberLazyListState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentEnabled by rememberUpdatedState(enabled)
    val changed by rememberUpdatedState(onChanged)
    fun leave() {
        val draft = editing
        if (draft == null) close()
        else if (!draft.writing) {
            draft.lookup?.cancel()
            if (draft.changed) draft.confirmation = Confirmation.DISCARD else editing = null
        }
    }
    fun write(draft: AccountDraft, delete: Boolean, success: String) {
        if (!currentEnabled || draft.writing || draft.lookup != null || editing !== draft) return
        draft.writing = true
        draft.error = null
        scope.launch {
            try {
                if (delete) models.deleteKey(draft.provider, changed)
                else models.save(draft.profile, draft.key.text.toString(), changed)
            } catch (e: OnlineException) {
                draft.error = e.reason
                return@launch
            } finally {
                draft.writing = false
            }
            draft.key.clearText()
            editing = null
            list.requestScrollToItem(0)
            Toast.makeText(context, success, Toast.LENGTH_SHORT).show()
        }
    }
    PocketModal(::leave, ModalSize.LIBRARY) { dismiss ->
        val draft = editing
        if (draft == null) {
            AccountList(models, enabled, list, dismiss) { profile ->
                editing = AccountDraft(profile, models.hasKey(profile))
            }
        } else key(draft) {
            val title = providerTitle(draft.provider)
            val saved = stringResource(R.string.online_account_saved_notice, title)
            val deleted = stringResource(R.string.online_account_deleted_notice)
            AccountEditor(models, draft, enabled, ::leave, save = { write(draft, false, saved) })
            draft.pickingSpeech?.let { speech ->
                CatalogPicker(draft, speech) { draft.pickingSpeech = null }
            }
            draft.confirmation?.let { action ->
                val deleting = action == Confirmation.DELETE
                val cancel = { draft.confirmation = null }
                PocketAlert(onDismissRequest = cancel,
                    title = { Text(stringResource(if (deleting) R.string.online_account_delete else R.string.online_account_discard)) },
                    text = { Text(if (deleting) stringResource(R.string.online_account_delete_detail, title)
                        else stringResource(R.string.online_account_discard_detail)) },
                    confirmButton = {
                        TextButton(enabled = !deleting || enabled, onClick = {
                            cancel()
                            if (deleting) write(draft, true, deleted)
                            else { draft.key.clearText(); editing = null }
                        }) {
                            Text(stringResource(if (deleting) R.string.action_delete else R.string.online_account_leave),
                                color = MaterialTheme.colorScheme.error)
                        }
                    },
                    dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.action_cancel)) } })
            }
        }
    }
}

@Composable
private fun ColumnScope.AccountList(
    models: OnlineModels, enabled: Boolean, list: LazyListState, close: () -> Unit, select: (OnlineProfile) -> Unit,
) {
    val groups = remember(models, models.revision) {
        OnlineProvider.entries.map(models::profile).partition(models::hasKey).toList()
    }
    val colors = MaterialTheme.colorScheme
    SheetHeader(stringResource(R.string.online_accounts), close)
    LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(start = 15.dp, end = 15.dp, top = 6.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column(Modifier.fillMaxWidth().background(colors.primaryContainer.copy(alpha = .78f), RoundedCornerShape(22.dp))
                .padding(15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Symbol(Glyph.Web, tint = colors.primary)
                    Text(stringResource(R.string.online_account_intro), color = colors.onPrimaryContainer,
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
                Text(stringResource(R.string.online_account_privacy), style = MaterialTheme.typography.bodySmall,
                    color = colors.onPrimaryContainer)
                if (!enabled) Note(stringResource(R.string.online_account_readonly), true)
            }
        }
        groups.forEachIndexed { index, providers ->
            if (providers.isNotEmpty()) {
                val saved = index == 0
                item { SectionTitle(stringResource(if (saved) R.string.online_account_saved else R.string.online_account_platforms)) }
                item {
                    Group {
                        providers.forEachIndexed { position, profile ->
                            if (position > 0) RowDivider(icon = true)
                            ProviderRow(profile, saved) { select(profile) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderRow(profile: OnlineProfile, saved: Boolean, select: () -> Unit) {
    val provider = profile.provider
    val colors = MaterialTheme.colorScheme
    val (mark, swatch) = when (provider) {
        OnlineProvider.DASHSCOPE, OnlineProvider.DASHSCOPE_INTL -> "A" to Color(0xffad4610)
        OnlineProvider.SILICONFLOW -> "SF" to Color(0xff5742b9)
        OnlineProvider.OPENAI -> "O" to Color(0xff146656)
        OnlineProvider.DEEPSEEK -> "D" to Color(0xff2658cb)
        OnlineProvider.MOONSHOT -> "K" to Color(0xff374151)
        OnlineProvider.ZHIPU -> "GL" to Color(0xff445caa)
        OnlineProvider.GROQ -> "G" to Color(0xffb03215)
        OnlineProvider.OPENROUTER -> "OR" to Color(0xff475375)
        OnlineProvider.CUSTOM -> "" to colors.primary
    }
    val capabilities = when {
        provider == OnlineProvider.CUSTOM && !saved -> stringResource(R.string.online_account_compatible)
        profile.speechApi == SpeechApi.NONE -> stringResource(R.string.online_account_text_only)
        else -> stringResource(R.string.online_account_text_speech)
    }
    val hint = if (saved) profile.baseUrl.substringAfter("https://").substringBefore('/') else capabilities
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = select)
        .heightIn(min = if (LocalQuestWindow.current) 72.dp else 64.dp)
        .padding(horizontal = 15.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(35.dp).background(swatch, RoundedCornerShape(11.dp)).clearAndSetSemantics { },
            contentAlignment = Alignment.Center) {
            if (mark.isEmpty()) Symbol(Glyph.Link, tint = colors.onPrimary, size = 20.dp)
            else Text(mark, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(providerTitle(provider), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Note(hint)
        }
        Symbol(Glyph.Chevron, size = 16.dp, tint = colors.outline)
    }
}

@Composable
private fun ColumnScope.AccountEditor(
    models: OnlineModels, draft: AccountDraft, enabled: Boolean, back: () -> Unit, save: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val current = draft.profile
    val available = enabled && !draft.writing
    val busy = draft.lookup != null
    val editable = available && !busy
    val retained = draft.saved && draft.sameAddress
    val hasKey = retained || draft.key.text.isNotBlank()
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val wasSecure = ((window?.attributes?.flags ?: 0) and secure) != 0
        window?.addFlags(secure)
        onDispose {
            if (!wasSecure) window?.clearFlags(secure)
            draft.key.clearText()
        }
    }
    LaunchedEffect(enabled) {
        if (!enabled) {
            draft.lookup?.cancel()
            draft.pickingSpeech = null
        }
    }
    LaunchedEffect(draft) {
        snapshotFlow { draft.key.text }.drop(1).collect { draft.catalogs = emptyMap() }
    }
    fun lookup(speech: Boolean) {
        if (draft.lookup != null) {
            draft.lookup?.cancel()
            return
        }
        if (!editable) return
        focus.clearFocus()
        draft.error = null
        draft.lookupSpeech = speech
        draft.catalogs = draft.catalogs - speech
        draft.lookup = scope.launch {
            try {
                val ids = models.listModels(current, draft.key.text.toString(), speech)
                draft.catalogs = draft.catalogs + (speech to ids)
                if (ids.isNotEmpty()) draft.pickingSpeech = speech
            } catch (e: OnlineException) {
                draft.error = e.reason
            } finally {
                draft.lookup = null
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(Glyph.Back, stringResource(R.string.action_back),
            Modifier.background(colors.surface.copy(alpha = .72f), CircleShape), enabled = !draft.writing, onClick = back)
        Text(providerTitle(draft.provider), Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (draft.writing) CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp)
        else Button(onClick = { focus.clearFocus(); save() }, enabled = editable && hasKey && draft.changed && current.hasTask,
            contentPadding = PaddingValues(horizontal = 15.dp, vertical = 9.dp)) {
            Text(stringResource(R.string.action_save))
        }
    }
    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
        .padding(start = 15.dp, end = 15.dp, top = 6.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!enabled) Note(stringResource(R.string.online_account_readonly), true)
        Panel {
            if (draft.provider.editableUrl) {
                OutlinedTextField(current.baseUrl, { value ->
                    draft.change(current.copy(baseUrl = value))
                }, Modifier.fillMaxWidth(), enabled = editable, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium, shape = MaterialTheme.shapes.medium,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    label = { Text(stringResource(R.string.online_account_address)) },
                    placeholder = { Text("https://api.example/v1") },
                    trailingIcon = if (draft.provider.baseUrl.isNotEmpty() && current.baseUrl != draft.provider.baseUrl) {
                        { RoundButton(Glyph.Refresh, stringResource(R.string.online_account_reset), enabled = editable) {
                            draft.change(current.copy(baseUrl = draft.provider.baseUrl))
                        } }
                    } else null)
                Note(stringResource(if (draft.provider == OnlineProvider.CUSTOM) R.string.online_account_address_note
                    else R.string.online_account_workspace))
            } else {
                Text(stringResource(R.string.online_account_address), style = MaterialTheme.typography.labelMedium,
                    color = colors.primary)
                Text(current.baseUrl, style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedSecureTextField(draft.key, Modifier.fillMaxWidth(), enabled = editable,
                textObfuscationMode = TextObfuscationMode.Hidden, shape = MaterialTheme.shapes.medium,
                label = { Text(stringResource(if (retained) R.string.online_account_replace else R.string.online_account_key)) })
            if (draft.saved && !retained) Note(stringResource(R.string.online_account_address_changed))
            Note(stringResource(R.string.online_account_key_note))
            if (draft.provider == OnlineProvider.SILICONFLOW) Note(stringResource(R.string.online_account_silicon_cost))
            val separate = draft.provider.taskCatalogs
            for (speech in if (separate) listOf(false, true) else listOf(false)) {
                val loading = busy && draft.lookupSpeech == speech
                OutlinedButton(onClick = { lookup(speech) }, enabled = loading || editable && hasKey,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)) {
                    if (loading) CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
                    else Symbol(if (!separate) Glyph.Refresh else if (speech) Glyph.Mic else Glyph.Translate, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(when {
                        loading -> R.string.online_account_cancel_fetch
                        !separate -> R.string.online_account_fetch
                        speech -> R.string.online_account_fetch_asr
                        else -> R.string.online_account_fetch_mt
                    }))
                }
            }
            val ids = draft.catalog(draft.lookupSpeech)
            Note(when {
                ids == null -> stringResource(if (separate) R.string.online_account_task_note else R.string.online_account_fetch_note)
                ids.isEmpty() -> stringResource(R.string.online_account_no_match)
                else -> pluralStringResource(R.plurals.online_account_fetched, ids.size, ids.size)
            })
        }
        SectionTitle(stringResource(R.string.online_account_models))
        Panel {
            if (draft.provider.dashScope) Note(stringResource(R.string.online_account_qwen_hint))
            ModelId(draft, editable, speech = false)
            if (draft.provider == OnlineProvider.CUSTOM) {
                Text(stringResource(R.string.online_account_asr_api), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    for (api in SpeechApi.entries) {
                        FilterChip(selected = current.speechApi == api, enabled = editable, onClick = {
                            draft.change(current.copy(speechApi = api))
                        }, label = {
                            Text(when (api) {
                                SpeechApi.NONE -> stringResource(R.string.online_account_asr_none)
                                SpeechApi.TRANSCRIPTIONS -> "Transcriptions"
                                SpeechApi.QWEN_ASR -> "Qwen-ASR"
                            })
                        })
                    }
                }
            }
            when {
                draft.provider.fixedSpeechModel -> Note(stringResource(R.string.online_account_asr_fixed))
                draft.hasSpeechPicker -> ModelId(draft, editable, speech = true)
                draft.provider != OnlineProvider.CUSTOM -> Note(stringResource(R.string.online_account_asr_unsupported))
            }
            if (!current.hasTask) Note(stringResource(R.string.online_account_need_task))
        }
        if (draft.saved) TextButton(onClick = {
            focus.clearFocus()
            draft.confirmation = Confirmation.DELETE
        }, modifier = Modifier.fillMaxWidth(), enabled = editable,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
            Text(stringResource(R.string.online_account_delete))
        }
    }
    draft.error?.let { reason ->
        val clear = { draft.error = null }
        PocketAlert(onDismissRequest = clear, text = { Text(onlineErrorText(reason)) },
            confirmButton = { TextButton(onClick = clear) { Text(stringResource(R.string.action_ok)) } })
    }
}

private fun AccountDraft.model(speech: Boolean) = if (speech) profile.speechModel else profile.translationModel

private fun AccountDraft.setModel(speech: Boolean, value: String) {
    change(if (speech) profile.copy(speechModel = value) else profile.copy(translationModel = value))
}

@Composable
private fun modelLabel(speech: Boolean) =
    stringResource(if (speech) R.string.online_account_speech else R.string.online_account_translation)

@Composable
private fun ModelId(draft: AccountDraft, enabled: Boolean, speech: Boolean) {
    val focus = LocalFocusManager.current
    OutlinedTextField(draft.model(speech), { draft.setModel(speech, it) }, Modifier.fillMaxWidth(),
        enabled = enabled, singleLine = true, textStyle = MaterialTheme.typography.bodyMedium,
        shape = MaterialTheme.shapes.medium, label = { Text(modelLabel(speech)) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii,
            imeAction = if (!speech && draft.hasSpeechPicker) ImeAction.Next else ImeAction.Done),
        trailingIcon = if (!draft.catalog(speech).isNullOrEmpty()) {
            { RoundButton(Glyph.Down, stringResource(R.string.online_account_pick), enabled = enabled) {
                focus.clearFocus()
                draft.pickingSpeech = speech
            } }
        } else null)
}

@Composable
private fun CatalogPicker(draft: AccountDraft, initialSpeech: Boolean, close: () -> Unit) {
    var speech by remember { mutableStateOf(initialSpeech) }
    var query by remember(speech) { mutableStateOf("") }
    val catalog = draft.catalog(speech)
    val switchable = draft.hasSpeechPicker && !draft.provider.taskCatalogs
    val matches = remember(catalog, query) { catalog.orEmpty().filter { it.contains(query.trim(), true) } }
    PocketModal(close, ModalSize.LIBRARY) { dismiss ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxHeight < 300.dp
            Column(Modifier.fillMaxSize()) {
                if (!compact) SheetHeader(if (switchable) stringResource(R.string.online_account_pick) else modelLabel(speech), dismiss)
                if (!compact && switchable) Box(Modifier.padding(horizontal = 15.dp)) {
                    Segments(listOf(stringResource(R.string.warm_mt), stringResource(R.string.warm_asr)),
                        if (speech) 1 else 0) { speech = it == 1 }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        label = { Text(if (compact) modelLabel(speech) else stringResource(R.string.online_account_search)) },
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search))
                    if (compact && switchable) RoundButton(if (speech) Glyph.Translate else Glyph.Mic,
                        modelLabel(!speech), onClick = { speech = !speech })
                    if (compact) RoundButton(Glyph.Close, stringResource(R.string.action_close), onClick = dismiss)
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 18.dp)) {
                    item {
                        Box(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                            Note(stringResource(if (matches.isEmpty()) R.string.online_account_no_match else R.string.online_account_choose))
                        }
                    }
                    items(matches, key = { it }) { model ->
                        val selected = model == draft.model(speech)
                        ActionRow(model, onClick = { draft.setModel(speech, model); dismiss() }) {
                            if (selected) Symbol(Glyph.Check, tint = MaterialTheme.colorScheme.primary)
                        }
                        RowDivider()
                    }
                }
            }
        }
    }
}
