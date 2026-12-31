package io.pocketosc.ui

import android.Manifest
import android.content.ClipData
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.core.content.edit
import io.pocketosc.MainActivity
import io.pocketosc.Page
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.network.pastedEndpoint
import io.pocketosc.ui.chat.PhrasesDialog
import io.pocketosc.ui.models.LocalModelRequest
import io.pocketosc.ui.models.ModelActionHost
import io.pocketosc.ui.models.ModelCenter
import io.pocketosc.ui.extensions.ExtensionCenter
import io.pocketosc.ui.models.rememberModelDialogs
import io.pocketosc.ui.quest.BackgroundHelp
import io.pocketosc.ui.quest.BackgroundSetupPrompt
import io.pocketosc.ui.settings.ScreenProtectionDialog
import kotlin.math.abs

internal fun installToolbox(activity: MainActivity) {
    activity.enableEdgeToEdge()
    activity.setContent { ToolboxContent(activity) }
}

private enum class Overlay { TARGET, WEB, MODELS, EXTENSIONS, PHRASES }

@Composable
internal fun ToolboxContent(activity: MainActivity) {
    CompositionLocalProvider(LocalDevice provides activity.deviceProfile) {
        ToolboxTheme(activity) { ToolboxWindow(activity) }
    }
}

@Composable
private fun ToolboxWindow(activity: MainActivity) {
    val tools = activity.tools
    val ui = tools.ui
    LaunchedEffect(activity.models.checking, activity.models.readyMask) { activity.onModelsChanged() }
    val focus = LocalFocusManager.current
    val pager = rememberToolPager(ui)
    val modelDialogs = rememberModelDialogs()
    var screenProtection by remember { mutableStateOf(false) }
    val network = networkAction(activity)
    var overlay by rememberSaveable { mutableStateOf<Overlay?>(null) }
    var section by rememberSaveable { mutableStateOf(ModelSection.VOICE) }
    fun show(next: Overlay) { focus.clearFocus(force = true); overlay = next }
    val close = { overlay = null }
    val target = { show(Overlay.TARGET) }
    val web = { show(Overlay.WEB) }
    val protect = { focus.clearFocus(force = true); screenProtection = true }
    val models: (ModelSection) -> Unit = { section = it; show(Overlay.MODELS) }
    val phrases = { show(Overlay.PHRASES) }
    val extensions = { show(Overlay.EXTENSIONS) }
    val colors = MaterialTheme.colorScheme
    val keepAwake = ui.cameraOpen
    SideEffect { activity.window.decorView.keepScreenOn = keepAwake }
    val headset = LocalDevice.current.headset
    Surface(Modifier.fillMaxSize(), color = colors.background, contentColor = colors.onSurface) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            val density = LocalDensity.current
            val ime = WindowInsets.ime.getBottom(density) > 0
            // A shallow split window may only have enough height for three rail items.
            // Share one row with the toolbar so every destination stays within reach.
            val inline = !ime && maxHeight < if (headset) 360.dp else 280.dp
            val rail = !ime && !inline && maxWidth >= 680.dp &&
                (headset || maxHeight < 520.dp || maxWidth >= 900.dp)
            val wide = maxWidth - (if (rail) 102.dp else 0.dp) >= (if (headset) 720.dp else 650.dp)
            val hideBars = maxHeight < 115.dp || (ime && maxHeight < 330.dp)
            val footer = if (hideBars || rail || inline || ime) 0.dp else if (headset) 94.dp else 84.dp
            val header = when {
                hideBars -> 0.dp
                inline -> if (headset) 84.dp else 66.dp
                headset -> 76.dp
                else -> 62.dp
            }
            val margin = if (maxWidth < 360.dp) 12.dp else 16.dp
            val body: @Composable () -> Unit = {
                Box(Modifier.fillMaxSize().background(colors.background)
                    .padding(start = if (rail) 92.dp else 0.dp)) {
                    ToolPages(activity, pager.state, wide, margin, target, web, protect, network)
                }
            }
            val bars: @Composable BoxScope.() -> Unit = {
                if (!hideBars) {
                    Header(tools, pager, target, web, inline, Modifier.fillMaxWidth().height(header)
                        .padding(start = if (rail) 92.dp else 0.dp)) {
                        models(if (ui.page == Page.TRACKING) ModelSection.BODY else ModelSection.VOICE)
                    }
                    if (!ime && !inline) ToolNavigation(tools, pager, rail, Modifier.align(if (rail) Alignment.CenterStart else Alignment.BottomCenter))
                }
                when (overlay) {
                    Overlay.TARGET -> TargetDialog(tools, network, close)
                    Overlay.WEB -> WebDialog(tools, network, close)
                    Overlay.MODELS -> ModelCenter(activity, section, close)
                    Overlay.EXTENSIONS -> ExtensionCenter(tools, close)
                    Overlay.PHRASES -> PhrasesDialog(tools.phrases, close)
                    else -> Unit
                }
                ModelActionHost(activity, modelDialogs)
                BackgroundSetupPrompt(activity, tools)
                if (tools.extensionRoutes.storageFailure) PocketAlert(
                    onDismissRequest = tools.extensionRoutes::dismissStorageFailure,
                    text = { Text(stringResource(R.string.extensions_selection_failed)) },
                    confirmButton = {
                        TextButton(onClick = tools.extensionRoutes::dismissStorageFailure) { Text(stringResource(R.string.action_ok)) }
                    })
                else if (tools.routes.storageFailure) PocketAlert(onDismissRequest = { tools.routes.storageFailure = false },
                    text = { Text(stringResource(R.string.models_save_failed)) }, confirmButton = {
                        TextButton(onClick = { tools.routes.storageFailure = false }) { Text(stringResource(R.string.action_ok)) }
                    })
                if (tools.serviceError.isNotEmpty()) PocketAlert(onDismissRequest = { tools.serviceError = "" },
                    text = { Text(notice(tools.serviceError)) }, confirmButton = {
                        TextButton(onClick = { tools.serviceError = "" }) { Text(stringResource(R.string.action_ok)) }
                    })
            }
            CompositionLocalProvider(LocalToolHeaderInset provides header, LocalToolBottomInset provides footer,
                LocalOpenModels provides models, LocalModelRequest provides modelDialogs.request,
                LocalOpenPhrases provides phrases, LocalOpenExtensions provides extensions) {
                Box(Modifier.widthIn(max = 1160.dp).fillMaxSize()) {
                    if (Build.VERSION.SDK_INT >= 31 && LocalGlass.current) GlassKit.Host(body, bars) else { body(); bars() }
                }
            }
        }
    }
    if (screenProtection) DisposableEffect(activity) {
        val screen = ScreenProtectionDialog(activity) { screenProtection = false }
        screen.show()
        onDispose { screen.dismiss() }
    }
}

@Composable
private fun Header(tools: PocketSession, pager: ToolPager, target: () -> Unit, web: () -> Unit,
                   inline: Boolean, modifier: Modifier, models: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val bg = colors.background
    val targetLabel = stringResource(R.string.osc_target)
    val endpoint = tools.osc.target
    val hasTarget = endpoint.endpoint != null
    val broadcast = tools.chat.publishing
    val captioning = tools.voice != null
    val headset = LocalDevice.current.headset
    val downloading = tools.components.downloadProgress()
    BoxWithConstraints(modifier.background(Brush.verticalGradient(listOf(bg, bg.copy(alpha = .86f), bg.copy(alpha = 0f))))
        .padding(horizontal = if (inline) 8.dp else 14.dp), contentAlignment = Alignment.CenterStart) {
        val readableWidth = maxWidth / LocalDensity.current.fontScale
        val compact = readableWidth < 410.dp
        val tight = inline || readableWidth < 350.dp
        val collapse = inline && maxWidth < (if (headset) 456.dp else 394.dp)
        val showTargetText = when {
            inline -> readableWidth >= 660.dp
            !hasTarget -> readableWidth >= if (headset) 310.dp else 282.dp
            headset -> readableWidth >= 352.dp
            else -> readableWidth >= 317.dp
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (tight) 6.dp else 10.dp)) {
            if (inline) ToolNavigation(tools, pager, rail = false, Modifier.weight(1f), inHeader = true)
            else PageTitle(pager, tight, Modifier.weight(1f))
            if (captioning) {
                RoundButton(Glyph.Mic, stringResource(R.string.voice_stop),
                    Modifier.background(colors.errorContainer, CircleShape), onClick = { tools.stopVoice() })
            } else if (broadcast) {
                RoundButton(Glyph.Stop, stringResource(R.string.stop_broadcast),
                    Modifier.background(colors.errorContainer, CircleShape), onClick = tools.chat::stop)
            } else if (!collapse) GlassPill {
                Row(Modifier.clip(CircleShape).clickable(onClick = target, role = Role.Button)
                    .semantics { contentDescription = targetLabel }
                    .height(if (LocalDevice.current.headset) 52.dp else 44.dp)
                    .padding(horizontal = if (tight) 11.dp else 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Symbol(Glyph.Target, size = 19.dp, tint = colors.primary)
                    if (showTargetText) Text(if (!hasTarget) stringResource(
                        if (compact) R.string.target_short else R.string.choose_target) else
                        if (compact) endpoint.host.ifBlank { notice(endpoint.label) } else notice(endpoint.label),
                        Modifier.widthIn(max = if (compact) 106.dp else 186.dp),
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!compact && (!inline || showTargetText)) Symbol(Glyph.Down, size = 12.dp, tint = colors.onSurfaceVariant)
                }
            }
            if (collapse) {
                var expanded by remember { mutableStateOf(false) }
                val actions = listOf(
                    MenuAction(targetLabel, Glyph.Target, choose = target),
                    MenuAction(stringResource(R.string.models_center), Glyph.Models, choose = models),
                    MenuAction(stringResource(R.string.web_control), Glyph.Web, choose = web)
                )
                ActionMenu(actions, expanded, { expanded = it }, width = 236.dp) { open ->
                    GlassPill {
                        RoundButton(Glyph.More, stringResource(R.string.nav_actions),
                            active = downloading != null, onClick = open)
                    }
                }
            } else GlassPill {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(contentAlignment = Alignment.Center) {
                        RoundButton(Glyph.Models, stringResource(R.string.models_center), active = downloading != null, onClick = models)
                        if (downloading != null) CircularProgressIndicator({ downloading.percent / 100f },
                            Modifier.size(38.dp), strokeWidth = 2.dp)
                    }
                    RoundButton(Glyph.Web, stringResource(R.string.web_control),
                        active = tools.webInfo.isNotBlank() && tools.remote.enabled(), onClick = web)
                }
            }
        }
    }
}

@Composable
private fun PageTitle(pager: ToolPager, tight: Boolean, modifier: Modifier) {
    val style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold,
        fontSize = (if (tight) 20 else 24).sp, lineHeight = 29.sp)
    val measurer = rememberTextMeasurer()
    // The hit targets on the right stay anchored throughout a swipe. Only the titles
    // travel. Inactive headings must not appear as duplicates to screen readers.
    BoxWithConstraints(modifier.fillMaxHeight().clipToBounds(), contentAlignment = Alignment.CenterStart) {
        for (page in Page.entries) {
            val full = stringResource(page.heading)
            val fits = measurer.measure(full, style, maxLines = 1).size.width <= constraints.maxWidth
            val title = if (fits) full else stringResource(page.label)
            val semantics = if (pager.state.currentPage == page.ordinal) Modifier.semantics { heading() }
                else Modifier.clearAndSetSemantics { hideFromAccessibility() }
            Text(title, semantics.graphicsLayer {
                val phase = pager.titleOffset(page.ordinal)
                alpha = 1f - abs(phase)
                translationX = abs(phase) * 7.dp.toPx()
                translationY = phase * size.height * .94f
            }, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun EndpointFields(hostLabel: String, host: String, portLabel: String, port: String,
                            changeHost: (String) -> Unit, changePort: (String) -> Unit) {
    fun editHost(input: String) {
        if (':' !in input) return changeHost(input)
        val pasted = pastedEndpoint(input) ?: return
        changeHost(pasted.address.hostAddress!!)
        changePort(pasted.port.toString())
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Keep all five port digits visible at large font scales and in narrow Quest panels.
        if (maxWidth / LocalDensity.current.fontScale < 246.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                EndpointField(hostLabel, host, Modifier.fillMaxWidth(), true, ::editHost)
                EndpointField(portLabel, port, Modifier.fillMaxWidth(), false, changePort)
            }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EndpointField(hostLabel, host, Modifier.weight(2.1f), true, ::editHost)
            EndpointField(portLabel, port, Modifier.weight(1f), false, changePort)
        }
    }
}

@Composable
private fun EndpointField(label: String, value: String, modifier: Modifier, ip: Boolean, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val limit = if (ip) 15 else 5
    OutlinedTextField(value, { input ->
        if (ip && ':' in input || input.length <= limit && input.all { it in '0'..'9' || (ip && it == '.') }) change(input)
    }, modifier = modifier, singleLine = true,
        shape = RoundedCornerShape(13.dp), label = { Text(label, fontSize = 12.sp, maxLines = 1) },
        placeholder = { if (ip) Text("192.168.1.2", fontSize = 12.sp) }, textStyle = MaterialTheme.typography.bodyMedium,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = colors.surfaceContainerLow,
            unfocusedContainerColor = colors.surfaceContainerLow,
            focusedTextColor = colors.onSurface,
            unfocusedTextColor = colors.onSurface,
            unfocusedLabelColor = colors.onSurfaceVariant,
            unfocusedBorderColor = colors.outline,
            focusedBorderColor = colors.primary,
            focusedLabelColor = colors.primary
        ),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false,
            keyboardType = if (ip) KeyboardType.Uri else KeyboardType.Number,
            imeAction = if (ip) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
}

internal fun interface NetworkAccess {
    fun request(notifications: Boolean, action: () -> Unit)
    operator fun invoke(action: () -> Unit) = request(notifications = true, action)
}

@Composable
internal fun networkAction(a: MainActivity, localNetwork: Boolean = true): NetworkAccess {
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        if (!localNetwork || Build.VERSION.SDK_INT < 37 || a.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED)
            pending?.invoke()
        else a.tools.serviceError = a.getString(R.string.local_permission)
        pending = null
    }
    return NetworkAccess { notifications, action ->
        val permissions = mutableListOf<String>()
        if (localNetwork && Build.VERSION.SDK_INT >= 37 && a.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED)
            permissions.add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        if (notifications && Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            && !a.getPreferences(0).getBoolean("notificationAsked", false)) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            a.getPreferences(0).edit { putBoolean("notificationAsked", true) }
        }
        if (permissions.isEmpty()) action()
        else { pending = action; launcher.launch(permissions.toTypedArray()) }
    }
}


@Composable
private fun WebDialog(tools: PocketSession, network: NetworkAccess, close: () -> Unit) {
    val panel = tools.remote
    val info = tools.webInfo
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var showCertificate by remember(panel.fingerprint()) { mutableStateOf(false) }
    PocketSheet(stringResource(R.string.web_control), close) {
        val active = panel.enabled()
        if (active) {
            Panel {
                StatusPill(if (tools.peer.isBlank()) stringResource(R.string.web_waiting)
                    else stringResource(R.string.web_peer) + " · " + tools.peer)
                val secure = panel.secureAddress()
                if (secure.isNotEmpty()) {
                    Note(stringResource(R.string.web_secure))
                    SelectionContainer { Text(secure, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompactAction(stringResource(R.string.web_copy)) {
                            scope.launch { clipboard.setClipEntry(ClipData.newPlainText("PocketOSC", secure).toClipEntry()) }
                        }
                        CompactAction(stringResource(R.string.web_cert)) { showCertificate = !showCertificate }
                    }
                    if (showCertificate) {
                        Note(stringResource(R.string.web_cert_info))
                        SelectionContainer { Text(panel.fingerprint(), style = MaterialTheme.typography.bodySmall) }
                    }
                } else if (info.startsWith("http://")) Note(stringResource(R.string.web_no_https), error = true)
                if (info.startsWith("http://")) Note(stringResource(R.string.web_http))
                SelectionContainer { Text(info) }
            }
            Group {
                ToggleRow(stringResource(R.string.web_mic_grant), tools.webMicrophone.allowed,
                    stringResource(R.string.web_mic_info)) { tools.webMicrophone.grant(it) }
                ToggleRow(stringResource(R.string.web_grant), tools.webModelControl,
                    stringResource(R.string.web_grant_detail)) { tools.webModelControl = it }
                ToggleRow(stringResource(R.string.web_services_grant), tools.webServices.allowed,
                    stringResource(R.string.web_services_info)) { tools.webServices.grant(it) }
                ToggleRow(stringResource(R.string.web_heart_grant), tools.webServices.heartAllowed,
                    stringResource(R.string.web_heart_info)) { tools.webServices.grantHeart(it) }
            }
            if (tools.webMicrophone.active) {
                Note(stringResource(R.string.web_mic_active))
                OutlinedButton(onClick = tools.webMicrophone::stop, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.web_mic_stop))
                }
            }
        } else if (info.isNotEmpty()) StatusNote(info, error = true)
        Note(stringResource(R.string.web_privacy))
        PrimaryAction(stringResource(if (active) R.string.web_close else R.string.web_open),
            icon = if (active) Glyph.Stop else Glyph.Web, stop = active) {
            if (active) { panel.close(); close() } else network(panel::openWifi)
        }
        BackgroundHelp()
    }
}
