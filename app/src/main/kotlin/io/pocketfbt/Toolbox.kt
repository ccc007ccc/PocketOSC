package io.pocketfbt

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.core.content.edit
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun installToolbox(activity: MainActivity) {
    activity.enableEdgeToEdge()
    activity.setContent { ToolboxContent(activity) }
}

@Composable
internal fun ToolboxContent(activity: MainActivity) {
    CompositionLocalProvider(LocalQuestWindow provides activity.questWindow) { ToolboxWindow(activity) }
}

@Composable
private fun ToolboxWindow(activity: MainActivity) {
    val tools = activity.tools
    val ui = activity.ui
    LaunchedEffect(activity.models.checking, activity.models.readyMask) { activity.onModelsChanged() }
    val focus = LocalFocusManager.current
    val pager = rememberToolPager(ui)
    var web by rememberSaveable { mutableStateOf(false) }
    var screenProtection by remember { mutableStateOf(false) }
    val network = networkAction(activity)
    var editTarget by rememberSaveable { mutableStateOf(false) }
    val openTarget = { focus.clearFocus(); editTarget = true }
    val openWeb = { focus.clearFocus(); web = true }
    val protectScreen = { focus.clearFocus(force = true); screenProtection = true }
    ToolboxTheme {
        TargetDialog(activity, editTarget, network) { editTarget = false }
        val colors = MaterialTheme.colorScheme
        if (web) WebDialog(tools, network) { web = false }
        if (tools.serviceError.isNotEmpty()) AlertDialog(onDismissRequest = { tools.serviceError = "" },
            text = { BlurDialogBackground(); Text(tools.serviceError) }, confirmButton = {
                TextButton(onClick = { tools.serviceError = "" }) { Text("知道了") }
            })
        val keepAwake = ui.cameraOpen
        SideEffect { activity.window.decorView.keepScreenOn = keepAwake }
        Surface(Modifier.fillMaxSize(), color = colors.background, contentColor = colors.onSurface) {
            val quest = LocalQuestWindow.current
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                val sideInset = if (quest) ((maxWidth - 1100.dp) / 2).coerceAtLeast(0.dp) else 0.dp
                ToolboxPanel(activity, pager, network, openTarget, openWeb, protectScreen,
                    Modifier.padding(horizontal = sideInset))
            }
        }
        if (screenProtection) {
            DisposableEffect(activity) {
                val screen = ScreenProtectionDialog(activity) { screenProtection = false }
                screen.show()
                onDispose { screen.dismiss() }
            }
        }
    }
}

@Composable
private fun ToolboxPanel(activity: MainActivity, pager: androidx.compose.foundation.pager.PagerState,
                         network: NetworkAccess, openTarget: () -> Unit, openWeb: () -> Unit,
                         protectScreen: () -> Unit, modifier: Modifier) {
    val tools = activity.tools
    val ui = activity.ui
    val chat = activity.chat
    val colors = MaterialTheme.colorScheme
    val quest = LocalQuestWindow.current
    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= (if (quest) 730.dp else 670.dp)
        val usableWidth = maxWidth / LocalDensity.current.fontScale.coerceAtLeast(1f)
        val inlineTabs = usableWidth >= (if (quest) 820.dp else 728.dp)
        val compact = usableWidth < 380.dp || (inlineTabs && usableWidth < 770.dp)
        val logo = usableWidth >= 400.dp && (!inlineTabs || usableWidth >= 750.dp)
        val density = LocalDensity.current
        // The recording layer stays out of the camera preview path.
        val useBlur = Build.VERSION.SDK_INT >= 31 && !ui.cameraOpen
        val source = if (useBlur) rememberGraphicsLayer() else null
        val strip = if (useBlur) rememberGraphicsLayer() else null
        val radius = with(density) { 14.dp.toPx() }
        val effect = remember(radius) { if (Build.VERSION.SDK_INT >= 31) toolbarBlur(radius) else null }
        SideEffect { strip?.renderEffect = effect }
        var headerHeight by remember { mutableIntStateOf(0) }
        val headerInset = if (headerHeight == 0) (if (inlineTabs) 64 else if (quest) 120 else 116).dp
                          else with(density) { headerHeight.toDp() }
        CompositionLocalProvider(LocalToolHeaderInset provides headerInset) {
            Box(Modifier.matchParentSize().toolbarSource(source).padding(horizontal = 16.dp)) {
                ToolPages(activity, pager, wide, openTarget, openWeb, protectScreen, network, Modifier.fillMaxSize())
            }
        }
        Column(Modifier.fillMaxWidth().onSizeChanged { headerHeight = it.height }
            .toolbarBackdrop(source, strip, colors.background).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                if (logo) {
                    Image(painterResource(R.drawable.icon), null, Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)))
                    Spacer(Modifier.width(7.dp))
                }
                val brandSize = if (compact) 17.sp else 19.sp
                Text("Pocket", fontSize = brandSize, fontWeight = FontWeight.Bold)
                Text("OSC", fontSize = brandSize, fontWeight = FontWeight.Bold, color = colors.primary)
                Spacer(Modifier.weight(1f))
                if (inlineTabs) Box(Modifier.width(if (quest) 400.dp else 310.dp)) { Tabs(tools, pager) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = openWeb, contentPadding = PaddingValues(5.dp),
                    modifier = Modifier.widthIn(min = 48.dp)) {
                    Text(if (tools.webInfo.isNotEmpty() && tools.remote.enabled()) "● 网页" else "网页")
                }
                if (chat.publishing) {
                    TextButton(onClick = chat::stop) { Text("停止广播", color = colors.error) }
                } else {
                    TargetButton(activity.osc.target, compact, openTarget)
                }
            }
            if (!inlineTabs) Tabs(tools, pager)
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun TargetButton(target: OscTarget, compact: Boolean, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val split = compact && target.endpoint != null
    Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = open)
        .heightIn(min = 48.dp).padding(horizontal = if (compact) 2.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.End) {
            Text(if (split) "OSC 目标 · UDP ${target.port}" else "OSC 目标",
                fontSize = 11.sp, lineHeight = 14.sp, color = colors.onSurfaceVariant, maxLines = 1)
            Text(when { split -> target.host; target.endpoint == null -> "设置地址"; else -> target.label }, maxLines = 1,
                overflow = TextOverflow.Ellipsis, fontSize = 13.sp, lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold, color = colors.primary)
        }
        Text("›", Modifier.padding(start = 6.dp), color = colors.primary, fontSize = 20.sp)
    }
}

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp), content = content)
    }
}

@Composable
internal fun Note(text: String, error: Boolean = false) {
    Text(text, fontSize = 13.sp, lineHeight = 19.sp,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun RowScope.Field(label: String, value: String, enabled: Boolean, ip: Boolean = false,
                            hint: String = "", limit: Int = if (ip) 15 else 5, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedTextField(value, { input ->
        if (input.length <= limit && input.all { it in '0'..'9' || (ip && it == '.') }) change(input)
    }, modifier = Modifier.weight(if (ip) 2.1f else 1f), enabled = enabled, singleLine = true,
        shape = RoundedCornerShape(13.dp), label = { Text(label, fontSize = 13.sp, maxLines = 1) },
        placeholder = { Text(hint, fontSize = 13.sp) }, textStyle = MaterialTheme.typography.bodyMedium,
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
        keyboardOptions = KeyboardOptions(keyboardType = if (ip) KeyboardType.Phone else KeyboardType.Number))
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
    AlertDialog(onDismissRequest = close, modifier = Modifier.fillMaxWidth(), title = { Text("网页控制") }, text = {
        BlurDialogBackground()
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (panel.enabled()) {
                Text(info, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                Note(if (tools.peer.isNotEmpty()) "当前控制设备 · " + tools.peer
                    else "等待首台设备连接。无需在手机上确认。")
                Note("用完后请关闭网页控制。")
            } else {
                Text(stringResource(R.string.remote_confirm))
                if (info.isNotEmpty()) Note(info, error = true)
            }
            BackgroundHelp()
        }
    }, confirmButton = {
        if (panel.enabled()) TextButton(onClick = { panel.close(); close() }) { Text("关闭网页", color = MaterialTheme.colorScheme.error) }
        else Button(onClick = { network(panel::openWifi) }) { Text("开启网页") }
    }, dismissButton = { TextButton(onClick = close) { Text(if (panel.enabled()) "完成" else "取消") } })
}
