package io.pocketosc.ui.tracking

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.pocketosc.MainActivity
import io.pocketosc.R
import io.pocketosc.TrackingState
import io.pocketosc.components.Phase
import io.pocketosc.pose.PoseModels
import io.pocketosc.solve.PoseSolver.Smoothing
import io.pocketosc.ui.ActionRow
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.Group
import io.pocketosc.ui.LocalNight
import io.pocketosc.ui.LocalOpenModels
import io.pocketosc.ui.LocalDevice
import io.pocketosc.ui.LocalToolBottomInset
import io.pocketosc.ui.LocalToolHeaderInset
import io.pocketosc.ui.ModelSection
import io.pocketosc.ui.Note
import io.pocketosc.ui.Panel
import io.pocketosc.ui.PocketSheet
import io.pocketosc.ui.PrimaryAction
import io.pocketosc.ui.RowDivider
import io.pocketosc.core.TrackerSelection
import io.pocketosc.ui.ToggleRow
import io.pocketosc.ui.Segments
import io.pocketosc.ui.Symbol
import io.pocketosc.ui.notice

private enum class TrackingStage { PHONE_GUIDE, INSTALL, STANDBY, PREVIEW }

@Composable
internal fun TrackingPage(activity: MainActivity, wide: Boolean) {
    val ui = activity.ui
    val stage = when {
        !activity.trackingCameraAvailable() -> TrackingStage.PHONE_GUIDE
        ui.cameraOpen -> TrackingStage.PREVIEW
        activity.trackingModelReady() -> TrackingStage.STANDBY
        else -> TrackingStage.INSTALL
    }
    val open = LocalOpenModels.current
    val models = { open(ModelSection.BODY) }
    val gap = Arrangement.spacedBy(14.dp)
    Column(Modifier.fillMaxSize().padding(top = LocalToolHeaderInset.current + 8.dp)) {
        Segments(listOf(stringResource(R.string.body_tab), stringResource(R.string.face_tab)),
            if (ui.faceMode) 1 else 0, enabled = !ui.active) { activity.setFaceMode(it == 1) }
        TrackingContent(activity, wide, stage, models, gap)
    }
}

@Composable
private fun TrackingContent(activity: MainActivity, wide: Boolean, stage: TrackingStage,
                            models: () -> Unit, gap: Arrangement.HorizontalOrVertical) {
    val ui = activity.ui
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val top = 12.dp
        val bottom = LocalToolBottomInset.current + if (stage == TrackingStage.PREVIEW) 8.dp else 18.dp
        val viewport = (maxHeight - top - bottom).coerceAtLeast(0.dp)
        val visualHeight = when (stage) {
            TrackingStage.PREVIEW -> if (wide) viewport.coerceAtLeast(130.dp)
                else (viewport * .47f).coerceIn(180.dp, 470.dp)
            TrackingStage.STANDBY -> (viewport * .24f).coerceIn(108.dp, 192.dp)
            else -> (viewport * .30f).coerceIn(108.dp, 218.dp)
        }
        val controls: @Composable () -> Unit = {
            if (ui.faceMode) FaceControls(activity, models)
            else when (stage) {
                TrackingStage.PHONE_GUIDE -> PhoneGuide()
                TrackingStage.INSTALL -> {
                    ModelTransfers(activity, models)
                    TrackingSettings(activity, models)
                    PlacementGuide()
                }
                TrackingStage.STANDBY, TrackingStage.PREVIEW -> {
                    if (ui.cameraOpen) Calibration(activity)
                    TrackingSettings(activity, models)
                    ModelTransfers(activity, models)
                }
            }
        }
        // A camera opened from the browser also starts with its controls in view.
        val scroll = key(stage, ui.faceMode) { rememberScrollState() }
        if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
            Column(Modifier.weight(1.1f).verticalScroll(rememberScrollState()).padding(top = top, bottom = bottom)) {
                CapturePanel(activity, stage, visualHeight, models)
            }
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(top = top, bottom = bottom),
                verticalArrangement = gap) { controls() }
        } else Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(top = top, bottom = bottom),
            verticalArrangement = gap) {
            CapturePanel(activity, stage, visualHeight, models)
            controls()
        }
    }
}

@Composable
private fun CapturePanel(activity: MainActivity, stage: TrackingStage, height: Dp, models: () -> Unit) {
    val live = stage == TrackingStage.PREVIEW
    Group {
        Box(Modifier.fillMaxWidth().height(height).background(Color(0xff0c1719))) {
            // Keep one preview attached across the transition. CameraX can read the
            // display rotation before binding, without opening a camera on page entry.
            if (stage == TrackingStage.STANDBY || live) CameraViews(activity, visible = live)
            if (live) ViewfinderControls(activity)
            else if (activity.ui.faceMode) FaceArtwork()
            else BodyArtwork(activity.ui.selection, LocalDevice.current.headset)
        }
        if (!live && activity.ui.faceMode) FaceIntro(activity, models)
        else if (!live) Introduction(activity, stage, models)
    }
}

@Composable
private fun Introduction(activity: MainActivity, stage: TrackingStage, models: () -> Unit) {
    val ui = activity.ui
    val remote = stage == TrackingStage.PHONE_GUIDE
    val setup = stage == TrackingStage.INSTALL
    val checking = setup && activity.models.checking
    val installing = setup && PoseModels.values().any { activity.models[it].requested }
    val interrupted = setup && PoseModels.values().any {
        val state = activity.models[it]
        state.phase == Phase.FAILED || (state.phase == Phase.MISSING && state.resumable)
    }
    val unavailable = setup && PoseModels.values().all { activity.models[it].phase == Phase.UNSUPPORTED }
    val permission = ui.settingsNeeded || ui.intro == stringResource(R.string.permission)
    val title = when {
        remote -> R.string.tracking_phone
        setup -> R.string.tracking_install
        permission -> R.string.tracking_allow_camera
        else -> R.string.tracking_position
    }
    val summary = when {
        remote -> stringResource(if (LocalDevice.current.headset) R.string.tracking_headset else R.string.tracking_no_camera)
        checking -> stringResource(R.string.tracking_checking)
        unavailable -> notice(activity.models[ui.model].error)
        installing -> stringResource(R.string.tracking_downloading)
        interrupted -> stringResource(R.string.tracking_resume_install)
        setup -> stringResource(R.string.tracking_model_hint)
        else -> ui.intro
    }
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 17.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(title), Modifier.semantics { heading() }, fontSize = 19.sp,
            fontWeight = FontWeight.Bold, lineHeight = 25.sp, textAlign = TextAlign.Center)
        Text(summary, Modifier.padding(top = 5.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
        if (checking) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
        if (!remote) Spacer(Modifier.height(16.dp))
        if (setup) {
            PrimaryAction(stringResource(if (installing || interrupted || unavailable) R.string.models_center else R.string.model_title),
                icon = Glyph.Models, action = models)
        } else if (!remote) {
            val focus = LocalFocusManager.current
            PrimaryAction(stringResource(if (ui.settingsNeeded) R.string.open_settings else R.string.open),
                icon = if (ui.settingsNeeded) Glyph.Settings else Glyph.Camera) {
                focus.clearFocus()
                activity.requestPreview()
            }
            Text(stringResource(R.string.setup), Modifier.padding(top = 10.dp), textAlign = TextAlign.Center,
                fontSize = 11.5.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PhoneGuide() {
    Group {
        ActionRow(stringResource(R.string.tracking_position), icon = Glyph.Camera,
            subtitle = stringResource(R.string.tracking_phone_position))
        RowDivider(icon = true)
        ActionRow(stringResource(R.string.tracking_enable_web), icon = Glyph.Web, tint = Color(0xff3973c2),
            subtitle = stringResource(R.string.tracking_same_wifi))
        RowDivider(icon = true)
        ActionRow(stringResource(R.string.tracking_browser), icon = Glyph.Link, tint = Color(0xff735ac1),
            subtitle = stringResource(R.string.tracking_browser_hint))
    }
}

@Composable
private fun PlacementGuide() {
    Group {
        ActionRow(stringResource(R.string.tracking_position), icon = Glyph.Camera,
            subtitle = stringResource(R.string.intro))
        RowDivider(icon = true)
        ActionRow(stringResource(R.string.tracking_stand), icon = Glyph.Body, tint = Color(0xff3973c2),
            subtitle = stringResource(R.string.instruction))
    }
}

@Composable
private fun ModelTransfers(activity: MainActivity, models: () -> Unit) {
    for (model in PoseModels.values()) {
        val state = activity.models[model]
        // A partial shared runtime also marks its other consumers resumable.
        // Avoid presenting those untouched models as additional paused downloads.
        val paused = state.phase == Phase.MISSING && state.resumable && state.ownBytes > 0
        if (!state.requested && !paused && state.phase != Phase.FAILED) continue
        val progress = (state.bytes.toFloat() / state.total.coerceAtLeast(1)).coerceIn(0f, 1f)
        val label = when {
            state.phase == Phase.FAILED -> stringResource(R.string.tracking_download_failed, model.label)
            paused -> stringResource(R.string.tracking_download_paused, model.label)
            state.phase == Phase.VERIFYING -> stringResource(R.string.tracking_verifying, model.label)
            else -> stringResource(R.string.tracking_progress, model.label, (progress * 100).toInt())
        }
        Group {
            ActionRow(label, icon = Glyph.Download, subtitle = notice(state.error.ifBlank { state.detail }),
                onClick = models)
            if (state.busy) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun BoxScope.CameraViews(activity: MainActivity, visible: Boolean) {
    AndroidView(factory = { context ->
        FrameLayout(context).apply {
            for (child in listOf(activity.preview, activity.overlay)) {
                (child.parent as? ViewGroup)?.removeView(child)
                addView(child, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
        }
    }, update = { it.visibility = if (visible) View.VISIBLE else View.INVISIBLE },
        modifier = Modifier.matchParentSize())
}

@Composable
private fun BoxScope.ViewfinderControls(activity: MainActivity) {
    val ui = activity.ui
    if (ui.ready) {
        Row(Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 17.dp, end = 70.dp)
            .background(Color(0xb3142021), CircleShape).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Spacer(Modifier.size(8.dp).background(Color(0xff67ffda), CircleShape))
            Text(stringResource(R.string.tracking_left), color = Color.White, fontSize = 11.5.sp, lineHeight = 16.sp)
            Spacer(Modifier.width(2.dp))
            Spacer(Modifier.size(8.dp).background(Color(0xffffbd87), CircleShape))
            Text(stringResource(R.string.tracking_right), color = Color.White, fontSize = 11.5.sp, lineHeight = 16.sp)
        }
    } else if (ui.status == stringResource(R.string.loading) || ui.status == stringResource(R.string.preparing_fit) ||
        ui.status in ui.lenses) {
        CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp),
            color = Color(0xff67ffda), strokeWidth = 3.dp)
    }
    if (ui.stats.isNotBlank()) Text(ui.stats, Modifier.align(Alignment.BottomCenter)
        .fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent,
            .34f to Color(0x98000000), 1f to Color(0xc0000000)))
        .padding(start = 12.dp, end = 12.dp, top = 18.dp, bottom = 10.dp),
        color = Color.White, fontSize = 11.5.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
    val focus = LocalFocusManager.current
    IconButton(onClick = { focus.clearFocus(); activity.closeCamera() },
        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).background(Color(0xb3142021), CircleShape)) {
        Symbol(Glyph.Close, description = stringResource(R.string.close), tint = Color.White)
    }
}

@Composable
private fun Calibration(activity: MainActivity) {
    val ui = activity.ui
    val focus = LocalFocusManager.current
    val active = ui.active
    val valid = (ui.height.toIntOrNull() ?: 0) in 50..300
    Panel {
        Text(notice(ui.status), Modifier.fillMaxWidth(), fontWeight = FontWeight.Medium, lineHeight = 19.sp)
        if (active && ui.progress < 100) {
            val progress by animateFloatAsState(ui.progress / 100f, label = "Standing calibration")
            LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
        }
        if (!active) HeightInput(ui)
        PrimaryAction(stringResource(when {
            active -> R.string.stop
            activity.osc.target.endpoint == null -> R.string.start
            else -> R.string.start_network
        }), enabled = active || (ui.ready && valid), icon = if (active) Glyph.Stop else Glyph.Body,
            stop = active) {
            focus.clearFocus()
            activity.toggleTracking()
        }
        if (ui.approximate) Note(stringResource(R.string.estimated_focal))
    }
}

@Composable
private fun HeightInput(ui: TrackingState) {
    val focus = LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    val invalid = ui.height.isNotEmpty() && (!editing || ui.height.length == 3) &&
        (ui.height.toIntOrNull() ?: 0) !in 50..300
    val showHint = invalid || (ui.cameraOpen && ui.height.isEmpty() && !editing)
    OutlinedTextField(value = ui.height, onValueChange = { next ->
        if (!ui.active && next.length <= 3 && next.all { it in '0'..'9' }) ui.height = next
    }, modifier = Modifier.fillMaxWidth().onFocusChanged { editing = it.isFocused },
        label = { Text(stringResource(R.string.height)) },
        supportingText = if (showHint) { { Text(stringResource(R.string.tracking_height_range)) } } else null,
        placeholder = { Text("50–300") }, singleLine = true, isError = invalid, enabled = !ui.active,
        shape = RoundedCornerShape(14.dp), keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
}

private enum class TrackingPicker { LENS, POINTS, CUSTOM, SMOOTHING }

@Composable
private fun SettingRow(title: String, value: String, icon: Glyph, tint: Color,
                       enabled: Boolean = true, action: () -> Unit) {
    ActionRow(title, value = value, icon = icon, tint = tint, enabled = enabled, onClick = action)
}

@Composable
internal fun TrackingSettings(activity: MainActivity, models: () -> Unit) {
    val ui = activity.ui
    var picker by remember(ui.cameraOpen, ui.active, ui.points, ui.customMask, ui.faceMode) { mutableStateOf<TrackingPicker?>(null) }
    val focus = LocalFocusManager.current
    fun show(which: TrackingPicker) { focus.clearFocus(); picker = which }
    val profiles = stringArrayResource(R.array.profiles).toList()
    Group {
        SettingRow(stringResource(if (ui.faceMode) R.string.face_model else R.string.tracking_model),
            if (ui.faceMode) ui.faceLabel else ui.model.label,
            Glyph.Models, Color(0xff00856e), action = models)
        RowDivider(icon = ui.cameraOpen)
        if (ui.cameraOpen) {
            val lens = ui.lenses.getOrNull(ui.lensIndex)
            SettingRow(stringResource(R.string.lens_title), lens?.let { notice(it) }
                ?: stringResource(R.string.automatic), Glyph.Camera, Color(0xff3973c2),
                enabled = ui.lenses.isNotEmpty()) { show(TrackingPicker.LENS) }
            RowDivider(icon = true)
        } else if (!ui.faceMode) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) { HeightInput(ui) }
            RowDivider()
        }
        if (!ui.faceMode) {
            val count = ui.selection.mask().countOneBits()
            val label = stringResource(R.string.point_label, count)
            SettingRow(stringResource(R.string.tracking_points),
                when (ui.points) {
                    0 -> stringArrayResource(R.array.point_modes).last() + " · " + label
                    1 -> stringArrayResource(R.array.point_modes).first()
                    else -> label
                },
                Glyph.Body, Color(0xff735ac1), enabled = !ui.active) { show(TrackingPicker.POINTS) }
            RowDivider()
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth / LocalDensity.current.fontScale < 320.dp) {
                ActionRow(stringResource(R.string.smoothing, profiles[ui.profile.ordinal]),
                    icon = Glyph.Tune, tint = Color(0xff3973c2), onClick = { show(TrackingPicker.SMOOTHING) })
            } else Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.smooth_title), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Segments(profiles, ui.profile.ordinal) { activity.smooth(Smoothing.values()[it]) }
            }
        }
    }
    if (!ui.faceMode) Note(stringResource(if (ui.active) R.string.switch_warning else R.string.privacy))
    val dismiss = { picker = null }
    when (picker) {
        TrackingPicker.LENS -> PocketSheet(stringResource(R.string.lens_title), dismiss) {
            Note(stringResource(if (ui.faceMode) R.string.face_lens_reset else R.string.switch_warning))
            Choices(ui.lenses.map { notice(it) }, ui.lensIndex) { index -> dismiss(); activity.selectLens(index) }
            TextButton(onClick = { dismiss(); activity.selectLens(ui.lenses.size) }) {
                Text(stringResource(R.string.restore))
            }
        }
        TrackingPicker.POINTS -> PocketSheet(stringResource(R.string.tracking_points), dismiss) {
            Note(stringResource(R.string.point_title))
            val counts = listOf(1, 3, 5, 6, 0)
            Choices(stringArrayResource(R.array.point_modes).toList(), counts.indexOf(ui.points)) { index ->
                if (counts[index] == 0) show(TrackingPicker.CUSTOM)
                else {
                    dismiss()
                    activity.setPoints(counts[index])
                }
            }
        }
        TrackingPicker.CUSTOM -> PocketSheet(stringResource(R.string.custom_points), dismiss) {
            var mask by remember(ui.customMask) { mutableIntStateOf(ui.customMask) }
            Note(stringResource(R.string.custom_hint))
            Group {
                stringArrayResource(R.array.tracker_names).forEachIndexed { index, name ->
                    if (index != 0) RowDivider()
                    val bit = 1 shl index
                    ToggleRow("${index + 1}  ·  $name", mask and bit != 0) { checked ->
                        mask = if (checked) mask or bit else mask and bit.inv()
                    }
                }
            }
            PrimaryAction(stringResource(R.string.custom_apply) + " · " +
                stringResource(R.string.point_label, mask.countOneBits()), enabled = mask != 0 && !ui.active) {
                activity.setCustomPoints(mask)
                dismiss()
            }
        }
        TrackingPicker.SMOOTHING -> PocketSheet(stringResource(R.string.smooth_title), dismiss) {
            Choices(profiles, ui.profile.ordinal) { index -> dismiss(); activity.smooth(Smoothing.values()[index]) }
        }
        null -> Unit
    }
}

@Composable
private fun Choices(options: List<String>, current: Int, select: (Int) -> Unit) {
    Group(Modifier.selectableGroup()) {
        options.forEachIndexed { index, value ->
            if (index > 0) RowDivider()
            Row(Modifier.fillMaxWidth().selectable(selected = current == index, role = Role.RadioButton,
                onClick = { select(index) }).heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(value, Modifier.weight(1f))
                if (current == index) Symbol(Glyph.Check, tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** The figure faces the observer. Its anatomical left is on the right of the screen. */
@Composable
private fun BoxScope.BodyArtwork(points: TrackerSelection, headset: Boolean) {
    val night = LocalNight.current
    val surface = MaterialTheme.colorScheme.surface
    val sky = if (night) listOf(Color(0xff112c31), Color(0xff144239), Color(0xff152c46))
        else listOf(Color(0xffdaf3f6), Color(0xffc6f4e5), Color(0xffdaebfd))
    val line = if (night) Color(0xff87e7d2) else Color(0xff126b64)
    val mint = if (night) Color(0xff50ffcd) else Color(0xff009c79)
    val pearl = if (night) Color(0xff154c44) else Color.White
    Canvas(Modifier.matchParentSize().clipToBounds()) {
        val unit = minOf(size.width / 220f, size.height / 196f)
        fun at(x: Float, y: Float) = center + Offset(x * unit, y * unit)
        fun edge(a: Offset, b: Offset, width: Float, color: Color) =
            drawLine(color, a, b, width * unit, StrokeCap.Round)
        drawRect(Brush.linearGradient(sky))
        drawCircle(Brush.radialGradient(listOf(mint.copy(alpha = .18f), Color.Transparent),
            center, 126 * unit), 126 * unit)
        for (r in listOf(61f, 91f, 121f)) {
            drawCircle(line.copy(alpha = .09f), r * unit, style = Stroke(unit))
        }
        for (sign in listOf(-1f, 1f)) {
            for (i in 0..6) for (j in -3..3) {
                drawCircle(line.copy(alpha = .18f - .02f * i), 1.15f * unit, at(sign * (103 + 10 * i), 10f * j))
            }
        }
        drawRect(Brush.verticalGradient(.38f to surface.copy(alpha = 0f), 1f to surface))
        for (sign in listOf(-1f, 1f)) {
            for (side in listOf(-1f, 1f)) {
                val corner = at(sign * 78, side * 76)
                edge(corner, at(sign * 56, side * 76), 3f, line.copy(alpha = .65f))
                edge(corner, at(sign * 78, side * 54), 3f, line.copy(alpha = .65f))
            }
        }
        drawOval(line.copy(alpha = .11f), at(-47f, 70f), Size(94 * unit, 13 * unit))
        drawOval(line.copy(alpha = .23f), at(-58f, 68f), Size(116 * unit, 18 * unit), style = Stroke(unit))
        val neck = at(0f, -39f)
        val waist = at(0f, 4f)
        fun joint(pos: Offset, active: Boolean) {
            if (active) drawCircle(mint.copy(alpha = .2f), 12 * unit, pos)
            drawCircle(if (active) pearl else line, (if (active) 7f else 4f) * unit, pos)
            drawCircle(if (active) mint else pearl, (if (active) 4.8f else 2.4f) * unit, pos)
        }
        val torso = Path().apply {
            for ((i, p) in listOf(at(-19f, -37f), at(19f, -37f), at(12f, 4f), at(-12f, 4f)).withIndex()) {
                if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
            }
            close()
        }
        drawPath(torso, mint.copy(alpha = .18f))
        edge(at(0f, -53f), waist, 3.8f, line)
        for (sign in listOf(-1f, 1f)) {
            val shoulder = at(sign * 19, -37f)
            val elbow = at(sign * 34, -15f)
            val hand = at(sign * 50, 1f)
            val hip = at(sign * 12, 4f)
            val knee = at(sign * 16, 38f)
            val ankle = at(sign * 21, 72f)
            edge(neck, shoulder, 3.6f, line)
            edge(shoulder, elbow, 3.6f, line)
            edge(elbow, hand, 3.6f, line)
            edge(shoulder, hip, 2.4f, line.copy(alpha = .65f))
            edge(waist, hip, 3.6f, line)
            edge(hip, knee, 4.2f, line)
            edge(knee, ankle, 4.2f, line)
            edge(ankle, at(sign * 31, 76f), 4.2f, line)
            for (pos in listOf(shoulder, hand, hip)) joint(pos, false)
            val side = if (sign > 0) 0 else 1
            joint(elbow, points.includes(7 + side))
            joint(knee, points.includes(4 + side))
            joint(ankle, points.includes(2 + side))
        }
        joint(waist, points.includes(1))
        joint(at(0f, -25f), points.includes(6))
        drawCircle(pearl, 11.5f * unit, at(0f, -62f))
        drawCircle(line, 11.5f * unit, at(0f, -62f), style = Stroke(3.4f * unit))
        if (headset) {
            drawRoundRect(line, at(-16f, -69f), Size(32 * unit, 14 * unit), CornerRadius(5 * unit))
            edge(at(-9f, -64f), at(-4f, -64f), 2f, pearl)
        }
    }
}
