package io.pocketosc.ui.chat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pocketosc.Page
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.Delivery
import io.pocketosc.chat.EDITOR_LIMIT
import io.pocketosc.chat.LINE_LIMIT
import io.pocketosc.chat.chatLines
import io.pocketosc.chat.editProblem
import io.pocketosc.chat.malformedText
import io.pocketosc.translation.VoiceDictation
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.LocalOpenPhrases
import io.pocketosc.ui.LocalQuestWindow
import io.pocketosc.ui.LocalToolBottomInset
import io.pocketosc.ui.LocalToolHeaderInset
import io.pocketosc.ui.NetworkAccess
import io.pocketosc.ui.RoundButton
import io.pocketosc.ui.StatusPill
import io.pocketosc.ui.Symbol
import io.pocketosc.ui.notice

@Composable
internal fun ChatPage(tools: PocketSession, wide: Boolean, openTarget: () -> Unit, network: NetworkAccess) {
    val chat = tools.chat
    val target = tools.osc.target
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val editorVisible = tools.ui.page == Page.TEXT
    val strings = LocalResources.current
    val request = deliveryAction(tools, network, telemetry = false)
    val phrases = LocalOpenPhrases.current
    var field by remember { mutableStateOf(TextFieldValue(chat.input.plain, TextRange(chat.input.plain.length))) }
    var warning by remember(chat.revision) { mutableStateOf("") }
    var options by remember(tools.ui.page) { mutableStateOf(false) }
    var languageSettings by remember(tools.ui.page) { mutableStateOf(false) }
    var voiceInput by rememberSaveable { mutableStateOf(false) }
    var pendingVoice by remember { mutableStateOf<DictationTake?>(null) }
    var voiceNotice by remember { mutableStateOf("") }
    var speechPreview by remember { mutableStateOf("") }
    var speechStatus by remember { mutableStateOf("") }
    var showSpeechSendStatus by remember { mutableStateOf(false) }
    val voiceDeliverySettings = VoiceDeliverySettings(target, chat.translate, chat.translationLanguage, chat.showOriginal)
    var voiceLive by remember(voiceDeliverySettings, editorVisible, voiceInput) { mutableStateOf(false) }
    var voiceAuto by remember(voiceDeliverySettings, editorVisible, voiceInput) { mutableStateOf(false) }
    val dictation = tools.dictation
    val recording = dictation?.busy == true
    if (languageSettings) TranslationDialog(tools) { languageSettings = false }
    val editorFocus = remember { FocusRequester() }
    var resumeEditing by remember { mutableStateOf(false) }
    LaunchedEffect(options, chat.locked, resumeEditing, voiceInput) {
        if (resumeEditing && !options && !chat.locked) {
            resumeEditing = false
            if (!voiceInput && editorFocus.requestFocus()) keyboard?.show()
        }
    }
    val unlocked = !chat.locked && !chat.busyManual
    val committed = field.composition == null && !chat.composing && field.text == chat.input.plain && warning.isEmpty()
    val canStartLive = chat.automaticChatAvailable && unlocked && committed && !voiceInput && (!chat.translate || chat.translationReady)
    val toggleLive = liveAction(tools, network, openTarget, canStartLive)
    val problem = chat.problemFor(chat.input.copy(telemetry = false))
    val valid = unlocked && committed && !recording && problem.isEmpty()
    val count = field.text.length
    val lines = chatLines(field.text)
    val formatted = chat.translate || chat.split
    val issue = warning.ifEmpty { if (chat.input.plain.isBlank()) "" else problem }
    val canSend = valid && target.endpoint != null
    val canUseOptions = canSend && chat.singlePageOptions
    fun edit(next: TextFieldValue) {
        if (chat.locked && !chat.busyManual ||
            field.composition == null && field.text != chat.input.plain) return
        val composing = next.composition != null
        // Selection moves are local. Finishing composition can commit without changing the text.
        if (next.text == field.text && composing == (field.composition != null) && composing == chat.composing) {
            field = next
            return
        }
        warning = editProblem(next.text)
        if (warning.isNotEmpty()) {
            if (composing) chat.editManual(next.text, composing = true)
            else if (chat.composing) {
                field = TextFieldValue(chat.input.plain, TextRange(chat.input.plain.length))
                chat.cancelManualComposition()
            }
            return
        }
        field = next
        chat.editManual(next.text, composing)
    }
    fun send() {
        if (canSend) request(Delivery.POST) else if (valid && target.endpoint == null) openTarget()
    }
    fun phrase(value: String) {
        options = false
        if (target.endpoint == null) { openTarget(); return }
        network.request(notifications = false) {
            if (tools.ui.page == Page.TEXT && tools.osc.target == target && value in tools.phrases.items && !chat.busyManual) chat.sendPhrase(value)
        }
    }
    fun cancelVoice() {
        pendingVoice?.live?.close()
        pendingVoice = null
        tools.cancelDictation()
    }
    fun switchInput() {
        voiceNotice = ""
        showSpeechSendStatus = false
        if (voiceInput) {
            cancelVoice()
            voiceInput = false
            resumeEditing = true
        } else {
            keyboard?.hide()
            focus.clearFocus()
            field = if (field.text == chat.input.plain) field.copy(composition = null)
                else TextFieldValue(chat.input.plain, TextRange(chat.input.plain.length))
            chat.cancelManualComposition()
            if (chat.live && !chat.liveWeb) {
                chat.setLive(false)
                voiceNotice = strings.getString(R.string.chat_live_off)
            }
            voiceInput = true
        }
    }
    fun toggleVoice(option: VoiceSendOption) {
        if (!editorVisible || !voiceInput || tools.ui.page != Page.TEXT || tools.osc.target != target) return
        when (option) {
            VoiceSendOption.LIVE -> {
                voiceLive = !voiceLive
                if (!voiceLive) pendingVoice?.live?.close()
            }
            VoiceSendOption.AUTO -> voiceAuto = !voiceAuto
        }
        voiceNotice = ""
    }
    LaunchedEffect(tools, focused) {
        if (!focused && tools.dictation != null) cancelVoice()
    }
    if (editorVisible && voiceInput) DisposableEffect(tools) {
        onDispose { cancelVoice() }
    }
    LaunchedEffect(dictation, pendingVoice) {
        if (dictation == null && pendingVoice != null) cancelVoice()
    }
    val partial = dictation?.partial.orEmpty()
    val take = pendingVoice
    val liveSnapshot = take?.outbound?.takeIf {
        editorVisible && focused && voiceLive && voiceInput && take.live != null && dictation === take.recording &&
            take.recording.isHeld && take.recording.stage == VoiceDictation.Stage.RECORDING && chat.maySendSpeech(it)
    }
    LaunchedEffect(take, liveSnapshot, partial) {
        if (liveSnapshot != null && partial.isNotBlank() && editProblem(partial).isEmpty()) {
            take.live?.offer(liveSnapshot.copy(text = partial))
        }
    }
    LaunchedEffect(dictation, dictation?.stage) {
        val take = pendingVoice ?: return@LaunchedEffect
        if (dictation !== take.recording || tools.dictation !== dictation || tools.ui.page != Page.TEXT ||
            !voiceInput || tools.screen?.hasWindowFocus() != true) return@LaunchedEffect
        when (dictation.stage) {
            VoiceDictation.Stage.COMPLETE -> {
                val spoken = dictation.original.trim()
                val next = take.draft.insert(chat.draftRevision, chat.input.plain, spoken)
                val auto = voiceAuto && take.auto && take.outbound != null
                val submitted = auto && chat.postSpeech(checkNotNull(take.outbound), spoken, take.live) {
                    val fallback = take.draft.insert(chat.draftRevision, chat.input.plain, spoken)
                    if (!chat.live && !chat.composing && !chat.input.telemetry && fallback != null &&
                        editProblem(fallback.text).isEmpty()) {
                        chat.editManual(fallback.text, composing = false)
                        if (editorVisible && voiceInput) {
                            field = TextFieldValue(fallback.text, TextRange(fallback.cursor))
                            voiceNotice = strings.getString(R.string.dictation_saved)
                        }
                        true
                    } else false
                }
                showSpeechSendStatus = submitted
                voiceNotice = when {
                    submitted -> dictation.notice
                    chat.live -> strings.getString(R.string.dictation_live)
                    !unlocked || chat.composing || next == null -> strings.getString(R.string.dictation_conflict)
                    malformedText(next.text) -> strings.getString(R.string.dictation_invalid)
                    editProblem(next.text).isNotEmpty() -> editProblem(next.text)
                    else -> {
                        edit(TextFieldValue(next.text, TextRange(next.cursor)))
                        if (auto) strings.getString(R.string.dictation_saved)
                        else dictation.notice.ifEmpty { strings.getString(R.string.dictation_ready) }
                    }
                }
                cancelVoice()
            }
            VoiceDictation.Stage.FAILED -> {
                voiceNotice = dictation.notice
                cancelVoice()
            }
            else -> Unit
        }
    }
    LaunchedEffect(chat.input.plain) {
        if (field.composition == null && field.text != chat.input.plain)
            field = TextFieldValue(chat.input.plain, TextRange(chat.input.plain.length))
    }
    if (editorVisible) DisposableEffect(chat) {
        onDispose {
            if (field.composition != null) field = TextFieldValue(chat.input.plain, TextRange(chat.input.plain.length))
            chat.cancelManualComposition()
        }
    }

    fun beginVoice(): Boolean {
        return if (chat.live) {
            voiceNotice = strings.getString(R.string.chat_end_live)
            false
        } else if (chat.composing || field.text != chat.input.plain) {
            voiceNotice = strings.getString(R.string.chat_updating)
            false
        } else if (tools.startDictation(live = voiceLive)) {
            val run = checkNotNull(tools.dictation)
            val snapshot = chat.speechDraft("")?.takeIf(chat::maySendSpeech)
            val live = if (voiceLive && snapshot != null) chat.speechPublication(active = {
                run.isHeld && tools.dictation === run && tools.ui.page == Page.TEXT && voiceInput && voiceLive
            }) { text, status ->
                speechPreview = text
                speechStatus = status
            } else null
            pendingVoice = DictationTake(
                run,
                DictationDraft(chat.draftRevision, field.text, field.selection.start, field.selection.end),
                snapshot, live, voiceAuto)
            voiceNotice = ""
            showSpeechSendStatus = false
            true
        } else {
            voiceNotice = strings.getString(R.string.chat_mic_error)
            false
        }
    }

    val colors = MaterialTheme.colorScheme
    val quest = LocalQuestWindow.current
    BoxWithConstraints(Modifier.fillMaxSize().padding(top = LocalToolHeaderInset.current,
        bottom = LocalToolBottomInset.current), contentAlignment = Alignment.BottomCenter) {
        val available = maxHeight / LocalDensity.current.fontScale.coerceAtLeast(1f)
        val tight = available < 233.dp
        val compressed = available < if (quest) 140.dp else 111.dp
        val gap = if (tight) 2.dp else 8.dp
        Column(Modifier.widthIn(max = if (wide) 740.dp else 640.dp).fillMaxSize().padding(bottom = gap),
            verticalArrangement = Arrangement.spacedBy(gap)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (available > 165.dp) ChatTimeline(chat.history, target.endpoint != null,
                    Modifier.fillMaxSize(), openTarget)
            }
            if (!tight && tools.phrases.items.isNotEmpty()) {
                PhraseStrip(tools.phrases.items, unlocked && !recording, phrases, ::phrase)
            }
            val detail = chat.translate || chat.live || chat.livePreview.isNotBlank()
            if (!tight && detail) Row(Modifier.fillMaxWidth().padding(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (chat.live) StatusPill(stringResource(if (chat.liveWeb) R.string.chat_live_web else R.string.chat_live_on))
                if (chat.livePreview.isNotEmpty()) Text(chat.livePreview, Modifier.weight(1f),
                    maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                else Spacer(Modifier.weight(1f))
                if (chat.translate) Row(Modifier.clip(CircleShape).clickable(enabled = unlocked && !recording) {
                    languageSettings = true
                }.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Symbol(Glyph.Translate, size = 18.dp, tint = colors.primary)
                    Spacer(Modifier.width(4.dp))
                    Text(notice(chat.translationLabel), color = colors.primary, fontSize = 13.sp)
                    Symbol(Glyph.Chevron, size = 13.dp, tint = colors.primary)
                }
            }
            val spoken = speechPreview.ifBlank { partial }.ifBlank { field.text }
            if (voiceInput && !tight && spoken.isNotBlank()) {
                Text(spoken, Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), maxLines = 3,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            }
            val voiceHint = when {
                !voiceInput -> ""
                voiceNotice.isNotEmpty() -> notice(voiceNotice)
                showSpeechSendStatus -> notice(chat.output)
                recording -> notice(speechStatus)
                !chat.automaticChatAvailable -> stringResource(R.string.dictation_captions)
                !voiceLive && !voiceAuto -> ""
                target.endpoint == null -> stringResource(R.string.dictation_target)
                !tools.lanGranted -> stringResource(R.string.dictation_permission)
                chat.translate && !chat.translationReady -> stringResource(R.string.dictation_model)
                voiceLive && voiceAuto -> stringResource(R.string.dictation_both)
                voiceLive -> stringResource(R.string.dictation_show)
                else -> stringResource(R.string.dictation_auto)
            }
            val status = voiceHint.ifBlank { notice(issue.ifBlank { chat.output }) }
            if (status.isNotBlank() && !tight) Box(Modifier.padding(horizontal = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(status, color = if (issue.isNotBlank() || chat.output.contains("失败")) colors.error else colors.onSurfaceVariant,
                    fontSize = 12.sp, lineHeight = 16.sp, maxLines = if (available < 355.dp) 1 else 3, overflow = TextOverflow.Ellipsis)
            }
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(if (tight) 23.dp else 28.dp),
                shadowElevation = if (tight) 0.dp else 2.dp, color = colors.surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = if (tight) 2.dp else 6.dp)) {
                    if (!compressed) Row(Modifier.fillMaxWidth().padding(start = 7.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        ManualSwitches(chat, Modifier.weight(1f), canStartLive, toggleLive,
                            voice = if (voiceInput) VoiceInputOptions(voiceLive, voiceAuto, recording, ::toggleVoice) else null
                        ) { focus.clearFocus(); languageSettings = true }
                        Box {
                            RoundButton(Glyph.More, stringResource(R.string.chat_settings), enabled = unlocked && !recording) {
                                options = true
                            }
                            DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                                fun dismiss() { options = false; focus.clearFocus() }
                                DropdownMenuItem(text = { Text(stringResource(R.string.chat_draft)) },
                                    leadingIcon = { Symbol(Glyph.Chat) }, enabled = canUseOptions,
                                    onClick = { options = false; resumeEditing = true; request(Delivery.DRAFT) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.chat_repeat)) },
                                    leadingIcon = { Symbol(Glyph.Clock) }, enabled = canUseOptions && chat.automaticChatAvailable,
                                    onClick = { dismiss(); request(Delivery.REPEAT) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.chat_clear)) },
                                    leadingIcon = { Symbol(Glyph.Close) }, enabled = count > 0 || warning.isNotEmpty(),
                                    onClick = { options = false; warning = ""; edit(TextFieldValue()) })
                                HorizontalDivider()
                                DropdownMenuItem(text = {
                                    Text(stringResource(R.string.chat_language) + " · " + notice(chat.translationLabel))
                                }, leadingIcon = { Symbol(Glyph.Translate) }, onClick = { dismiss(); languageSettings = true })
                                DropdownMenuItem(text = { Text(stringResource(R.string.chat_phrase)) },
                                    leadingIcon = { Symbol(Glyph.Phrases) }, onClick = { dismiss(); phrases() })
                                DropdownMenuItem(text = { Text(stringResource(R.string.nav_settings)) },
                                    leadingIcon = { Symbol(Glyph.Settings) }, onClick = { dismiss(); tools.ui.page = Page.SETTINGS })
                                if (tight && tools.phrases.items.isNotEmpty()) {
                                    HorizontalDivider()
                                    for (value in tools.phrases.items) DropdownMenuItem(
                                        text = { Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        leadingIcon = { Symbol(Glyph.Send) }, onClick = { phrase(value) })
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(end = 4.dp, top = 1.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        ManualInputModeButton(voiceInput, enabled = !chat.publishing, onClick = ::switchInput)
                        if (voiceInput) ManualDictationField(Modifier.weight(1f), tools,
                            editorVisible && focused && unlocked && chat.automaticChatAvailable,
                            dictation, notice = { voiceNotice = it }, finish = {
                                tools.finishDictation()
                                pendingVoice?.live?.close()
                            }, cancel = {
                                if (pendingVoice != null) voiceNotice = strings.getString(R.string.chat_cancel_voice)
                                cancelVoice()
                            }, start = ::beginVoice)
                        else {
                            val input = Modifier.weight(1f).focusRequester(editorFocus).onPreviewKeyEvent { event ->
                                val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
                                if (!enter || !(event.isCtrlPressed || event.isMetaPressed)) return@onPreviewKeyEvent false
                                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0 && field.composition == null) send()
                                true
                            }
                            BasicTextField(field, ::edit, modifier = input, enabled = !chat.publishing,
                                readOnly = chat.sending && !chat.busyManual,
                                cursorBrush = SolidColor(colors.primary),
                                maxLines = if (tight) 1 else if (available < 350.dp) 2 else 4,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                                decorationBox = { inner ->
                                    val shape = RoundedCornerShape(22.dp)
                                    Box(Modifier.fillMaxWidth().heightIn(min = if (quest) 52.dp else 46.dp)
                                        .background(colors.surfaceContainer, shape)
                                        .then(if (issue.isNotEmpty()) Modifier.border(1.dp, colors.error, shape) else Modifier)
                                        .padding(horizontal = 14.dp, vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                                        if (field.text.isEmpty()) Text(stringResource(R.string.chat_placeholder),
                                            maxLines = 1, color = colors.onSurfaceVariant, overflow = TextOverflow.Ellipsis)
                                        inner()
                                    }
                                })
                        }
                        val stop = chat.busyManual || chat.publishing
                        val sendColor = when { stop -> colors.error; valid -> colors.primary; else -> colors.surfaceVariant }
                        val ink = when { stop -> colors.onError; valid -> colors.onPrimary; else -> colors.outline }
                        val sendLabel = stringResource(when {
                            chat.publishing -> R.string.stop_broadcast
                            stop -> R.string.chat_cancel
                            target.endpoint == null && valid -> R.string.choose_target
                            else -> R.string.chat_send
                        })
                        Box(Modifier.size(if (quest) 52.dp else 44.dp).clip(CircleShape).background(sendColor)
                            .clickable(enabled = stop || valid, role = Role.Button) {
                                if (stop) chat.stop() else send()
                            }, contentAlignment = Alignment.Center) {
                            Symbol(if (stop) Glyph.Stop else Glyph.Send, description = sendLabel, tint = ink, size = 23.dp)
                        }
                    }
                    if (available > 148.dp) Row(Modifier.fillMaxWidth().heightIn(min = 29.dp)
                        .padding(start = 10.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (tight && status.isNotEmpty()) Text(status, Modifier.weight(1f), fontSize = 11.5.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = if (issue.isNotEmpty()) colors.error else colors.onSurfaceVariant)
                        else if (tools.phrases.items.isEmpty() || tight) Row(Modifier.weight(1f)
                            .clip(CircleShape).clickable(role = Role.Button) { focus.clearFocus(); phrases() }.padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Symbol(Glyph.Phrases, size = 15.dp, tint = colors.primary)
                            Spacer(Modifier.width(5.dp))
                            Text(stringResource(if (tools.phrases.items.isEmpty()) R.string.chat_add_phrase else R.string.chat_phrase),
                                fontSize = 11.5.sp, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else Text(stringResource(R.string.chat_public), Modifier.weight(1f), fontSize = 11.5.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                        if (lines > 1 && !formatted) Text(stringResource(R.string.chat_lines, lines, LINE_LIMIT),
                            Modifier.padding(horizontal = 7.dp), fontSize = 11.5.sp,
                            color = if (lines > LINE_LIMIT) colors.error else colors.onSurfaceVariant)
                        Text(if (formatted) stringResource(R.string.chat_pages, count, EDITOR_LIMIT, CHAT_LIMIT)
                            else "$count / $CHAT_LIMIT", fontSize = 11.5.sp,
                            color = if (!formatted && count > CHAT_LIMIT) colors.error else colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun PhraseStrip(items: List<String>, enabled: Boolean, manage: () -> Unit, send: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        RoundButton(Glyph.Phrases, stringResource(R.string.chat_phrase), active = true, onClick = manage)
        LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            items(items, key = { it }) { value ->
                Text(value.lineSequence().first(), Modifier.widthIn(max = 240.dp)
                    .clip(CircleShape).background(colors.surface)
                    .clickable(enabled = enabled, role = Role.Button, onClickLabel = stringResource(R.string.chat_send)) { send(value) }
                    .padding(horizontal = 13.dp, vertical = if (LocalQuestWindow.current) 13.dp else 9.dp),
                    fontWeight = FontWeight.Medium, maxLines = 1, fontSize = 13.sp, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
