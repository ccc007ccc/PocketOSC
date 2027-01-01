package io.pocketosc.ui.tracking

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pocketosc.MainActivity
import io.pocketosc.R
import io.pocketosc.core.FaceFrame
import io.pocketosc.ui.models.FaceDeviceButtons
import io.pocketosc.ui.models.LocalModelRequest
import io.pocketosc.ui.models.ModelAction
import io.pocketosc.ui.models.ModelRequest
import io.pocketosc.solve.FaceSolver
import io.pocketosc.solve.FaceCalibration
import io.pocketosc.ui.*
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
internal fun BoxScope.FaceArtwork() {
    val night = LocalNight.current
    val color = if (night) Color(0xff66efce) else Color(0xff076b62)
    val surface = MaterialTheme.colorScheme.surface
    val backdrop = if (night) Color(0xff153d39) else Color(0xffc6f4e5)
    Canvas(Modifier.matchParentSize()) {
        val u = minOf(size.width / 250, size.height / 184)
        fun at(x: Float, y: Float) = center + Offset(x * u, y * u)
        val line = Stroke(width = 3.4f * u, cap = StrokeCap.Round)
        drawRect(Brush.verticalGradient(listOf(backdrop, surface)))
        for (r in listOf(61f, 84f, 108f)) drawCircle(color.copy(alpha = .1f), r * u, style = Stroke(u))
        drawOval(color.copy(alpha = .08f), at(-38f, -53f), Size(76*u, 91*u))
        drawOval(color, at(-38f, -53f), Size(76*u, 91*u), style = line)
        drawArc(color, 25f, 130f, false, at(-14f, -4f), Size(28*u, 22*u), style = line)
        for (s in listOf(-1f, 1f)) {
            drawCircle(color, 4.1f*u, at(15*s, -15f))
            drawLine(color, at(15*s, 36f), at(15*s, 47f), 3*u)
            drawLine(color, at(15*s, 47f), at(51*s, 61f), 3*u, StrokeCap.Round)
            drawCircle(color, 4*u, at(51*s, 61f))
            for (k in listOf(-1f, 1f)) {
                val corner = at(93*s, 64*k)
                drawLine(color, corner, at(74*s, 64*k), 3*u, StrokeCap.Round)
                drawLine(color, corner, at(93*s, 45*k), 3*u, StrokeCap.Round)
            }
            for (n in 0..4) drawCircle(color.copy(alpha = .55f), 1.6f*u, at(59*s, (n-2)*10f))
        }
    }
}

@Composable
private fun FaceProfile(activity: MainActivity) {
    val ui = activity.ui
    val enabled = !ui.active && !activity.tools.benchmarkRunning && ui.neutral != FaceCalibration.State.SAMPLING
    Segments(listOf(stringResource(R.string.face_basic), stringResource(R.string.face_glr)),
        if (ui.enhancedFace) 1 else 0, enabled = enabled) { activity.selectFaceModel(it == 1) }
    FaceDeviceButtons(activity.tools, ui.enhancedFace)
}

@Composable
internal fun FaceIntro(activity: MainActivity, models: () -> Unit) {
    val ui = activity.ui
    val model = activity.models.face(ui.enhancedFace)
    val camera = activity.trackingCameraAvailable()
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, top = 12.dp, end = 18.dp, bottom = 17.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!camera) {
            Note(stringResource(R.string.face_only_phone))
            return@Column
        }
        if (ui.settingsNeeded || ui.intro == stringResource(R.string.permission)) Note(stringResource(R.string.permission))
        FaceProfile(activity)
        val missingRuntime = ui.faceDevices.runtime(ui.enhancedFace)?.takeIf { model.ready && !activity.models.glrNpuReady }
        val id = missingRuntime ?: ui.faceModel
        val state = activity.tools.components[id]
        if (!state.ready) {
            if (state.busy) LinearProgressIndicator(
                { (state.bytes.toFloat() / state.total.coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
            if (state.error.isNotBlank()) Note(notice(state.error))
            val request = LocalModelRequest.current
            PrimaryAction(stringResource(when {
                !state.canDownload -> R.string.models_center
                missingRuntime != null -> R.string.models_download
                else -> R.string.face_install
            }), icon = Glyph.Models) {
                if (activity.tools.components[id].canDownload) request(ModelRequest(id, ModelAction.DOWNLOAD))
                else models()
            }
        } else {
            PrimaryAction(stringResource(if (ui.settingsNeeded) R.string.open_settings else R.string.open),
                icon = if (ui.settingsNeeded) Glyph.Settings else Glyph.Camera, action = activity::requestPreview)
        }
    }
}

@Composable
internal fun FaceControls(activity: MainActivity, models: () -> Unit) {
    val ui = activity.ui
    if (!activity.trackingCameraAvailable()) return
    if (ui.cameraOpen) Panel {
        val frame = ui.faceFrame
        Text(notice(ui.status), fontWeight = FontWeight.Medium)
        if (ui.faceBackend.isNotEmpty()) Text(ui.faceBackend, fontSize = 13.sp,
            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            for ((part, label) in listOf(FaceFrame.FACE to R.string.face_label, FaceFrame.LEFT to R.string.face_left,
                FaceFrame.RIGHT to R.string.face_right, FaceFrame.UPPER to R.string.face_torso)) {
                val active = frame.detected(part)
                Text((if (active) "● " else "○ ") + stringResource(label), fontSize = 12.sp,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val sampling = ui.neutral == FaceCalibration.State.SAMPLING
        PrimaryAction(stringResource(when {
            ui.active -> R.string.stop
            activity.osc.target.endpoint == null -> R.string.face_start
            else -> R.string.face_send
        }), enabled = ui.active || (ui.ready && !sampling), stop = ui.active, icon = if (ui.active) Glyph.Stop else Glyph.Camera,
            action = activity::toggleTracking)
        if (ui.active && ui.nativeFace) ui.avatarFace?.let { supported ->
            Note(stringResource(if (supported) R.string.face_avatar_ready else R.string.face_avatar_missing))
        }
        Meter(R.string.face_blink, frame.value(FaceSolver.BLINK))
        Meter(R.string.face_jaw, frame.value("v2/JawOpen"))
        if (ui.enhancedFace) Meter(R.string.face_tongue, frame.value("v2/TongueOut"))
        Meter(R.string.face_smile, max(frame.value("v2/MouthSmileLeft"), frame.value("v2/MouthSmileRight")))
        if (ui.faceHands) {
            Meter(R.string.face_grip_left, frame.value("PocketOSC/Hand/Left/Grip"))
            Meter(R.string.face_grip_right, frame.value("PocketOSC/Hand/Right/Grip"))
        }
        if (ui.faceUpper) {
            Meter(R.string.face_raise_left, frame.value("PocketOSC/Upper/Left/Raise"))
            Meter(R.string.face_raise_right, frame.value("PocketOSC/Upper/Right/Raise"))
        }
        if (!ui.active) {
            val ready = ui.neutral == FaceCalibration.State.READY
            when (ui.neutral) {
                FaceCalibration.State.SAMPLING -> Note(stringResource(R.string.face_hold))
                FaceCalibration.State.READY -> Note(stringResource(R.string.face_centered))
                FaceCalibration.State.RETRY -> Note(stringResource(R.string.face_retry))
                FaceCalibration.State.OFF -> Unit
            }
            if (sampling) LinearProgressIndicator({ ui.neutralProgress / 100f }, Modifier.fillMaxWidth())
            OutlinedButton(onClick = activity::adjustNeutral, modifier = Modifier.fillMaxWidth(),
                enabled = sampling || ready || (ui.ready && frame.detected(FaceFrame.FACE))) {
                Text(stringResource(when {
                    sampling -> R.string.face_cancel
                    ready -> R.string.face_reset
                    else -> R.string.face_center
                }))
            }
        }
    }
    Group {
        ToggleRow(stringResource(R.string.face_native), ui.nativeFace, enabled = !ui.active) {
            activity.faceOptions(it, ui.expressions, ui.faceHands, ui.faceUpper)
        }
        RowDivider()
        ToggleRow(stringResource(R.string.face_expressions), ui.expressions, enabled = !ui.active) {
            activity.faceOptions(ui.nativeFace, it, ui.faceHands, ui.faceUpper)
        }
        RowDivider()
        ToggleRow(stringResource(R.string.face_fingers), ui.faceHands, enabled = !ui.active) {
            activity.faceOptions(ui.nativeFace, ui.expressions, it, ui.faceUpper)
        }
        RowDivider()
        ToggleRow(stringResource(R.string.face_upper), ui.faceUpper, enabled = !ui.active) {
            activity.faceOptions(ui.nativeFace, ui.expressions, ui.faceHands, it)
        }
    }
    if (ui.cameraOpen && !ui.active) FaceProfile(activity)
    if (activity.trackingModelReady()) TrackingSettings(activity, models)
    else Group { ActionRow(ui.faceLabel, icon = Glyph.Models, onClick = models) }
}

@Composable
private fun Meter(label: Int, level: Float) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f), fontSize = 13.sp)
        LinearProgressIndicator({ level }, Modifier.weight(2f))
        Text("${(100 * level).roundToInt()}%", Modifier.width(52.dp), fontSize = 12.sp, textAlign = TextAlign.End)
    }
}
