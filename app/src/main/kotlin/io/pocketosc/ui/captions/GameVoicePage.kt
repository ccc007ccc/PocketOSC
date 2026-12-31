package io.pocketosc.ui.captions

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.pocketosc.AppSettings
import io.pocketosc.DeviceProfile
import io.pocketosc.MainActivity
import io.pocketosc.Page
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.components.Phase
import io.pocketosc.network.OscTarget
import io.pocketosc.translation.*
import io.pocketosc.ui.ActionRow
import io.pocketosc.ui.PocketAlert
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.Group
import io.pocketosc.ui.LocalNight
import io.pocketosc.ui.LocalOpenModels
import io.pocketosc.ui.LocalDevice
import io.pocketosc.ui.ModelSection
import io.pocketosc.ui.NetworkAccess
import io.pocketosc.ui.Note
import io.pocketosc.ui.Panel
import io.pocketosc.ui.PocketSheet
import io.pocketosc.ui.PrimaryAction
import io.pocketosc.ui.RowDivider
import io.pocketosc.ui.Symbol
import io.pocketosc.ui.ToggleRow
import io.pocketosc.ui.ToolColumn
import io.pocketosc.ui.models.CloudNotice
import io.pocketosc.ui.models.providerTitle
import io.pocketosc.ui.models.ModelFeature
import io.pocketosc.ui.models.setupModels
import io.pocketosc.ui.models.SharedModels
import io.pocketosc.ui.models.SharingRow
import io.pocketosc.ui.models.taskLabel
import io.pocketosc.online.ModelRoute
import io.pocketosc.online.OnlineProfile
import io.pocketosc.sharing.ModelPeer
import io.pocketosc.ui.notice
import io.pocketosc.ui.quest.BackgroundHelp
import kotlin.math.sin
import kotlinx.coroutines.delay

/** Bind consent to what the user saw, even if the web controller is editing the same session. */
private data class CaptionRequest(
    val target: OscTarget, val choices: TranslationOptions, val backend: SpeechBackend, val mt: TextModel,
    val asrDevice: GgufDevice, val mtDevice: GgufDevice,
    val speech: OnlineProfile?, val translation: OnlineProfile?, val followGameMic: Boolean,
    val lanSpeech: ModelPeer?, val lanText: ModelPeer?,
    val speechExtension: ModelRoute.Extension?, val textExtension: ModelRoute.Extension?,
)

private fun PocketSession.captionRequest() = CaptionRequest(osc.target, captionOptions, speechBackend,
    offline.textModel, offline.speechDevice, offline.textDevice, routes.speech, routes.translation, followGameMic,
    routes.peer(true), routes.peer(false), routes.extension(true), routes.extension(false))
private val PocketSession.captionBusy get() = chat.locked || chat.live || benchmarkRunning || dictationBusy
private val OscTarget.hasGame get() = endpoint?.address is java.net.Inet4Address

private fun PocketSession.startProblem(request: CaptionRequest): Int = when {
    captionBusy -> R.string.cap_busy
    voice != null || !speechReady || !request.target.hasGame || captionRequest() != request -> R.string.cap_changed
    else -> 0
}

private class CaptionVisit {
    var foreground by mutableStateOf(false)
    var confirmation by mutableStateOf<CaptionRequest?>(null)
    var micRequest by mutableStateOf<CaptionRequest?>(null)
    var approved: CaptionRequest? = null
    var warning by mutableIntStateOf(0)

    fun current(tools: PocketSession) = foreground && tools.ui.page == Page.CAPTIONS && tools.voice == null &&
        tools.screen?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true

    fun leave() {
        foreground = false
        confirmation = null
        micRequest = null
        approved = null
    }

    fun validate(tools: PocketSession, request: CaptionRequest): Boolean {
        if (!current(tools)) return false
        warning = tools.startProblem(request)
        return warning == 0
    }
}

@Composable
private fun rememberCaptionVisit(tools: PocketSession, network: NetworkAccess): CaptionVisit {
    val context = LocalContext.current
    val lifecycle = (LocalActivity.current as MainActivity).lifecycle
    val visible = tools.ui.page == Page.CAPTIONS
    val visit = remember(tools, visible) { CaptionVisit() }
    if (visible) DisposableEffect(visit, lifecycle) {
        // Leaving discards unfinished consent, never a session already started by the user.
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> visit.foreground = true
                Lifecycle.Event.ON_STOP -> visit.leave()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            visit.leave()
        }
    }
    fun hasMic() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun requestNetwork(request: CaptionRequest) {
        if (!visit.validate(tools, request)) return
        visit.approved = request
        network.request(notifications = true) {
            if (visit.approved !== request) return@request
            visit.approved = null
            if (!visit.validate(tools, request)) return@request
            if (!hasMic()) visit.warning = R.string.cap_blocked
            else if (!tools.lanGranted) visit.warning = R.string.local_permission
            else tools.startVoice(request.target, request.choices)
        }
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val request = visit.micRequest
        visit.micRequest = null
        if (request != null && visit.current(tools)) {
            if (granted && hasMic()) requestNetwork(request) else visit.warning = R.string.cap_blocked
        }
    }
    visit.confirmation?.let { request ->
        ConfirmCaptions(request, tools.startProblem(request), dismiss = { visit.confirmation = null }) {
            visit.confirmation = null
            if (visit.validate(tools, request)) {
                if (hasMic()) requestNetwork(request)
                else {
                    visit.micRequest = request
                    mic.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        }
    }
    return visit
}

@Composable
private fun ConfirmCaptions(request: CaptionRequest, reason: Int, dismiss: () -> Unit, confirm: () -> Unit) {
    val languages = request.choices.targets.map { notice(mtLanguages.getValue(it)) }.joinToString(" → ")
    val output = if (request.choices.showOriginal) stringResource(R.string.cap_with_original, languages) else languages
    PocketAlert(onDismissRequest = dismiss, title = { Text(stringResource(R.string.cap_ask)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(16.dp))
                    .padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(request.target.label, color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
                    Text(output, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                val extensions = listOfNotNull(request.speechExtension, request.textExtension)
                val cloud = request.speech != null || request.translation != null || extensions.any { it.cloud }
                if (extensions.isNotEmpty()) Note(stringResource(R.string.extensions_catalog_warning))
                for (extension in extensions.distinct()) {
                    Note(stringResource(R.string.extensions_center) + " · " +
                        (extension.record?.manifest?.name ?: stringResource(R.string.extensions_status_unavailable)))
                }
                request.speech?.let { Note(stringResource(R.string.warm_asr) + " · " + providerTitle(it.provider)) }
                request.translation?.let { Note(stringResource(R.string.warm_mt) + " · " + providerTitle(it.provider)) }
                val shared = request.lanSpeech != null || request.lanText != null || extensions.any { it.lan }
                if (extensions.any { it.lan }) Note(stringResource(R.string.extensions_lan_plaintext))
                if (request.lanSpeech != null) Note(stringResource(R.string.sharing_dictation) + " · " + request.lanSpeech.address)
                if (request.lanText != null) Note(stringResource(R.string.sharing_text) + " · " + request.lanText.address)
                if (request.followGameMic) {
                    Text(stringResource(R.string.cap_follow_consent))
                    if (cloud || !shared) Note(stringResource(if (cloud) R.string.cap_follow_cloud else R.string.cap_follow_local))
                } else Text(stringResource(when {
                    cloud -> R.string.cap_cloud_consent
                    shared -> R.string.sharing_captions
                    else -> R.string.cap_consent
                }))
                if (cloud) Note(stringResource(R.string.models_retry_cost))
                Note(stringResource(R.string.cap_consent_note))
                if (reason != 0) Note(stringResource(reason), error = true)
            }
        }, confirmButton = {
            Button(onClick = confirm, enabled = reason == 0) { Text(stringResource(R.string.cap_start)) }
        }, dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(R.string.action_cancel)) }
        })
}

@Composable
internal fun GameVoicePage(tools: PocketSession, wide: Boolean, network: NetworkAccess, openTarget: () -> Unit) {
    val visit = rememberCaptionVisit(tools, network)
    val openModels = LocalOpenModels.current
    val active = tools.voice
    var help by remember(visit) { mutableStateOf(false) }
    val showHelp = { help = true }
    if (help) CaptionHelp(tools.followGameMic) { help = false }
    val controls: @Composable () -> Unit = {
        CaptionHero(tools, visit, openTarget) { openModels(ModelSection.VOICE) }
        if (active != null) CaptionResults(active, tools.lastVoiceCaption)
        CaptionSetup(tools, openTarget, { openModels(ModelSection.VOICE) }, if (active != null) showHelp else null)
    }
    val settings: @Composable () -> Unit = {
        val options = tools.captionOptions
        CaptionOptions(options, active == null && tools.ui.page == Page.CAPTIONS) { next ->
            // A concurrent edit to another option must not be overwritten or block a local tap.
            if (tools.ui.page == Page.CAPTIONS) tools.updateCaptionOptions(options, next)
        }
        if (active == null) {
            if (LocalDevice.current == DeviceProfile.QUEST) BackgroundHelp()
            Group { CaptionHelpRow(showHelp) }
        }
    }
    if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ToolColumn(Modifier.weight(1f)) { controls() }
        ToolColumn(Modifier.weight(1f)) { settings() }
    } else ToolColumn(Modifier.fillMaxWidth()) {
        controls()
        settings()
    }
}

@Composable
private fun CaptionHero(tools: PocketSession, visit: CaptionVisit, openTarget: () -> Unit, openModels: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val active = tools.voice
    val target = tools.osc.target
    val visible = tools.ui.page == Page.CAPTIONS && visit.foreground
    val listening = active?.captureReady == true
    val titleId = when {
        active == null -> R.string.cap_idle
        active.inputSilenced -> R.string.cap_input_wait
        !listening -> R.string.cap_starting
        active.gameMic == GameMic.WAITING -> R.string.cap_wait_mic
        active.gameMic == GameMic.MUTED -> R.string.cap_game_muted
        active.gameMic == GameMic.OPEN -> R.string.cap_game_open
        else -> R.string.cap_listening
    }
    val subline = stringResource(when {
        tools.webMicrophone.captioning && tools.followGameMic -> R.string.web_mic_follow
        tools.webMicrophone.captioning -> R.string.web_mic_captions
        active?.inputSilenced == true -> R.string.cap_input_wait_hint
        active?.gameMic == GameMic.WAITING -> R.string.cap_wait_hint
        tools.followGameMic -> R.string.cap_follow_hint
        active == null -> R.string.cap_idle_hint
        else -> R.string.cap_listening_hint
    })
    // Changing recognition status belongs below Stop. Keep the disclosure and button in place.
    val detail = when {
        active?.inputSilenced == true -> ""
        active != null && !listening -> notice(tools.voiceNotice.ifBlank { active.status })
        active != null && active.status.isNotBlank() -> notice(active.status)
        active?.stream?.phase == VoiceStreamPhase.PARTIAL -> stringResource(R.string.cap_partial)
        active != null -> ""
        visit.warning != 0 && visit.warning != R.string.cap_busy -> stringResource(visit.warning)
        !target.hasGame && tools.targetLocked -> notice(tools.targetLockHint)
        tools.captionBusy -> stringResource(R.string.cap_busy)
        else -> notice(tools.voiceNotice)
    }
    Group {
        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(
            colors.primaryContainer.copy(alpha = .54f), colors.surface, colors.surface
        ))).padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 17.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            VoicePrint(active.takeIf { visible && listening }, standby = active == null)
            Text(stringResource(titleId), Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
                color = colors.onSurface, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center)
            CloudNotice(tools, speech = true, translation = true)
            Text(subline, Modifier.padding(top = 5.dp),
                color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
            if (active == null && LocalDevice.current == DeviceProfile.PICO) {
                Text(stringResource(R.string.cap_pico_hint), Modifier.padding(top = 5.dp),
                    color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(16.dp))
            when {
                active != null -> PrimaryAction(stringResource(R.string.cap_stop), enabled = visible, icon = Glyph.Stop, stop = true) {
                    if (tools.voice === active) tools.stopVoice()
                }
                !target.hasGame -> PrimaryAction(stringResource(R.string.cap_select_device),
                    enabled = visible && !tools.targetLocked, icon = Glyph.Target, action = openTarget)
                tools.offline.switching -> PrimaryAction(stringResource(R.string.models_switching),
                    enabled = visible, icon = Glyph.Models, action = openModels)
                !tools.speechReady -> PrimaryAction(stringResource(if (tools.routes.external) R.string.cap_prepare else R.string.cap_setup_models),
                    enabled = visible, icon = Glyph.Models, action = setupModels(tools, ModelFeature.CAPTIONS))
                else -> PrimaryAction(stringResource(R.string.cap_start), enabled = visible &&
                    !tools.captionBusy && visit.micRequest == null, icon = Glyph.Mic) {
                    if (visit.current(tools)) {
                        visit.approved = null
                        visit.warning = 0
                        visit.confirmation = tools.captionRequest()
                    }
                }
            }
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Note(detail, error = active == null)
                if (active == null && visit.warning == R.string.cap_blocked) MicSettings { visit.warning = 0 }
            }
        }
    }
}

/**
 * A still illustration in standby, then a rolling history of phone microphone levels.
 * Only the drawing phase reads the history. It resets when capture ends or this page is hidden.
 */
@Composable
private fun VoicePrint(listening: VoiceTranslation?, standby: Boolean) {
    val dark = LocalNight.current
    val primary = MaterialTheme.colorScheme.primary
    val mint = if (dark) Color(0xff56ecc0) else Color(0xff08a782)
    val aqua = if (dark) Color(0xff84e3e4) else Color(0xff34c8b8)
    val halo = if (dark) Color(0xff0f6f5c) else Color(0xff72e5c3)
    val history = remember(listening) { mutableStateOf(FloatArray(42)) }
    if (listening != null) LaunchedEffect(listening) {
        while (true) {
            val sample = listening.level
            val last = history.value
            if (sample > 0f || last.any { it > 0f }) {
                val next = FloatArray(last.size)
                last.copyInto(next, destinationOffset = 1, endIndex = last.lastIndex)
                next[0] = sample
                history.value = next
            }
            delay(75)
        }
    }
    Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val trace = history.value
            val extent = center.x - 33.dp.toPx()
            val count = (extent / 5.4.dp.toPx()).toInt().coerceIn(1, trace.size)
            val pitch = extent / count
            val weight = (pitch * .55f).coerceIn(1.7.dp.toPx(), 3.8.dp.toPx())
            val radius = 24.dp.toPx()
            val signal = trace.first().coerceIn(0f, 1f)
            val brush = Brush.horizontalGradient(listOf(aqua, mint, primary, mint, aqua))
            drawCircle(brush = Brush.radialGradient(listOf(halo.copy(.27f), Color.Transparent),
                center, radius * 2.15f), radius = radius * 2.15f)
            for (side in intArrayOf(-1, 1)) for (index in 0 until count) {
                val t = (index + .5f) / count
                val x = center.x + side * (32.dp.toPx() + extent * t)
                val envelope = (1f - t * t) * (1f - t * .36f)
                val amplitude = if (standby) {
                    val shape = .49f + .29f * sin(19f * t + side * .7f) + .17f * sin(index * 2.31f)
                    shape * envelope
                } else trace[index] * envelope
                val half = size.height * .38f * amplitude.coerceIn(0f, 1f)
                val alpha = if (standby || listening != null) 1f - .66f * t else .32f
                drawLine(brush, Offset(x, center.y - half), Offset(x, center.y + half + .1f),
                    strokeWidth = weight, cap = StrokeCap.Round, alpha = alpha)
            }
            drawCircle(halo.copy(.14f), radius * (1.24f + signal * .47f))
            drawCircle(halo.copy(.24f), radius * (1.09f + signal * .26f))
            drawCircle(Brush.linearGradient(listOf(primary, mint), center - Offset(radius, radius),
                center + Offset(radius, radius)), radius)
        }
        Symbol(Glyph.Mic, size = 25.dp, tint = if (dark) Color(0xff063e34) else Color.White)
    }
}

@Composable
private fun CaptionSetup(tools: PocketSession, openTarget: () -> Unit, openModels: () -> Unit, help: (() -> Unit)?) {
    val target = tools.osc.target
    val name = tools.discovery.devices.singleOrNull { it.target == target }?.name
    var sharing by remember(tools.ui.page) { mutableStateOf(false) }
    if (sharing) SharedModels(tools) { sharing = false }
    val status = if (tools.speechReady) taskLabel(tools, true) + " → " + taskLabel(tools, false)
        else modelStatus(tools)
    Group {
        ActionRow(name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.cap_device), icon = Glyph.Target,
            subtitle = if (target.hasGame) target.label else stringResource(R.string.cap_no_device),
            tint = Color(0xff3576c6), onClick = openTarget)
        RowDivider(icon = true)
        ActionRow(stringResource(if (tools.routes.external) R.string.models_routes else R.string.cap_models), subtitle = status, icon = Glyph.Models, onClick = openModels)
        RowDivider(icon = true)
        if (!tools.speechReady || tools.routes.shared) {
            SharingRow(tools) { sharing = true }
            RowDivider(icon = true)
        }
        ToggleRow(stringResource(R.string.cap_follow), tools.followGameMic, icon = Glyph.Mic,
            enabled = tools.voice == null && tools.ui.page == Page.CAPTIONS, onChange = tools::followGameMic)
        if (help != null) {
            RowDivider(icon = true)
            CaptionHelpRow(help)
        }
    }
}

@Composable
private fun CaptionHelpRow(help: () -> Unit) {
    ActionRow(stringResource(R.string.cap_help), icon = Glyph.Info, tint = Color(0xff65778d), onClick = help)
}

@Composable
private fun modelStatus(tools: PocketSession): String {
    if (tools.routes.shared && listOf(true, false).any { task ->
            tools.routes.peer(task)?.let { it !== tools.sharing.client?.peer } == true
        }) return stringResource(R.string.sharing_lost)
    val states = buildList {
        if (tools.routes.local(true)) add(tools.components[tools.speechBackend.component])
        if (tools.routes.local(false)) add(tools.components[tools.offline.textModel.component])
    }
    return when {
        tools.offline.checkingModel.isNotEmpty() ->
            stringResource(R.string.models_device_checking, tools.offline.checkDevice.label)
        tools.offline.switching -> stringResource(R.string.models_switching)
        states.any { it.phase == Phase.CHECKING || it.phase == Phase.VERIFYING } ->
            stringResource(R.string.status_checking)
        states.any { it.phase == Phase.FAILED || it.phase == Phase.UNSUPPORTED } ->
            stringResource(R.string.cap_check_models)
        states.any { it.busy } -> {
            val percent = states.sumOf { it.bytes } * 100 / states.sumOf { it.total }.coerceAtLeast(1)
            stringResource(R.string.cap_loading, percent.coerceIn(0, 100).toInt())
        }
        states.all { it.ready } -> stringResource(R.string.cap_check_models)
        tools.dictationReady -> stringResource(R.string.cap_need_mt)
        tools.translationModelReady -> stringResource(R.string.cap_need_asr)
        else -> stringResource(R.string.cap_need_both)
    }
}

@Composable
private fun CaptionResults(active: VoiceTranslation, sent: String) {
    val colors = MaterialTheme.colorScheme
    Panel {
        Text(stringResource(R.string.cap_transcript), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
        if (active.transcript.isBlank()) Note(stringResource(R.string.cap_empty_transcript))
        else SelectionContainer { Text(active.transcript, style = MaterialTheme.typography.bodyLarge) }
        HorizontalDivider(color = colors.outlineVariant)
        Text(stringResource(R.string.cap_last_caption), color = colors.primary,
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        if (sent.isBlank()) Note(stringResource(R.string.cap_empty_caption))
        else SelectionContainer { Text(sent, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium) }
    }
}

@Composable
private fun MicSettings(onGranted: () -> Unit = {}) {
    val context = LocalContext.current
    val device = LocalDevice.current
    val quest = device == DeviceProfile.QUEST
    var unavailable by remember { mutableStateOf(false) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Returning from system settings never grants consent to start captioning.
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) onGranted()
    }
    if (quest) Note(stringResource(R.string.bg_quest_steps))
    if (unavailable) Note(stringResource(if (quest) R.string.bg_quest_manual else R.string.cap_settings_hint))
    else TextButton(onClick = {
        unavailable = !AppSettings.open(context, device) { settings.launch(it) }
    }) { Text(stringResource(if (quest) R.string.bg_android_settings else R.string.open_settings)) }
}

@Composable
private fun CaptionHelp(followGameMic: Boolean, close: () -> Unit) {
    PocketSheet(stringResource(R.string.cap_help), close) {
        Group {
            ActionRow(stringResource(R.string.cap_device), subtitle = stringResource(R.string.cap_tip_lan),
                icon = Glyph.Target, tint = Color(0xff3576c6))
            RowDivider(icon = true)
            ActionRow(stringResource(R.string.cap_transcript), subtitle = stringResource(
                if (followGameMic) R.string.cap_follow_consent else R.string.cap_tip_speech), icon = Glyph.Mic)
            RowDivider(icon = true)
            ActionRow(stringResource(R.string.cap_languages), subtitle = stringResource(R.string.cap_tip_language), icon = Glyph.Translate)
            RowDivider(icon = true)
            ActionRow(stringResource(R.string.cap_last_caption), subtitle = stringResource(R.string.cap_tip_chat),
                icon = Glyph.Chat, tint = Color(0xff3576c6))
        }
        MicSettings()
    }
}

@Composable
private fun CaptionOptions(options: TranslationOptions, enabled: Boolean, update: (TranslationOptions) -> Unit) {
    val targets = options.targets
    var reorder by remember(enabled, targets.size > 1) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Group {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 38.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.cap_languages), Modifier.weight(1f).semantics { heading() },
                    fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                if (enabled && targets.size > 1) {
                    TextButton(onClick = { reorder = true }) { Text(stringResource(R.string.cap_order)) }
                } else Symbol(Glyph.Translate, tint = colors.primary)
            }
            Note(stringResource(if (enabled) R.string.cap_lang_hint else R.string.cap_lang_lock))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val count = if (maxWidth / LocalDensity.current.fontScale >= 238.dp) 2 else 1
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (group in mtLanguages.keys.chunked(count)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (code in group) {
                            val position = targets.indexOf(code)
                            val selected = position >= 0
                            val canToggle = enabled && (!selected || targets.size > 1)
                            val shape = RoundedCornerShape(15.dp)
                            Row(Modifier.weight(1f).heightIn(min = if (LocalDevice.current.headset) 56.dp else 48.dp)
                                .clip(shape).background(if (selected) colors.primaryContainer else colors.surfaceContainerLow)
                                .toggleable(selected, enabled = canToggle, role = Role.Checkbox) {
                                    update(options.copy(targets = if (selected) targets - code else targets + code))
                                }.padding(horizontal = 12.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(23.dp).background(if (selected) colors.primary else colors.surfaceVariant,
                                    CircleShape), contentAlignment = Alignment.Center) {
                                    if (selected) Text((position + 1).toString(), color = colors.onPrimary,
                                        fontSize = 11.5.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold)
                                    else Symbol(Glyph.Add, tint = colors.onSurfaceVariant, size = 14.dp)
                                }
                                Text(notice(mtLanguages.getValue(code)), color = if (selected) colors.onPrimaryContainer
                                    else colors.onSurface, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    fontSize = 14.sp, lineHeight = 18.sp)
                            }
                        }
                    }
                }
            }
        }
        RowDivider()
        ToggleRow(stringResource(R.string.cap_show_original), options.showOriginal, enabled = enabled) {
            update(options.copy(showOriginal = it))
        }
        RowDivider()
        ToggleRow(stringResource(R.string.cap_show_labels), options.labels, enabled = enabled) {
            update(options.copy(labels = it))
        }
    }
    if (reorder) PocketSheet(stringResource(R.string.cap_order_title), { reorder = false }) {
        Group {
            targets.forEachIndexed { index, code ->
                if (index > 0) RowDivider()
                val label = notice(mtLanguages.getValue(code))
                ActionRow("${index + 1}   $label") {
                    if (index > 0) TextButton(onClick = {
                        val next = targets.toMutableList()
                        next.add(index - 1, next.removeAt(index))
                        update(options.copy(targets = next))
                    }) {
                        Symbol(Glyph.Send, size = 16.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.cap_move_up))
                    }
                }
            }
        }
    }
}
