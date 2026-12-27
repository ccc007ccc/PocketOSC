package io.pocketfbt

import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider

internal val LocalToolHeaderInset = staticCompositionLocalOf { 0.dp }

internal fun Modifier.toolbarSource(source: GraphicsLayer?) = if (source == null) this else drawWithContent {
    source.record { this@drawWithContent.drawContent() }
    drawLayer(source)
}

// Replay just the strip behind the header into the GPU blur layer. The source is
// already a display list from this frame, so there is no screenshot or bitmap readback.
internal fun Modifier.toolbarBackdrop(source: GraphicsLayer?, strip: GraphicsLayer?, tint: Color) = drawWithContent {
    val radius = 14.dp.toPx()
    if (source != null && strip != null && source.size.width > 0 && size.height > 0f) {
        val stripHeight = (size.height + radius * 3).toInt()
        strip.record(size = IntSize(size.width.toInt(), stripHeight)) {
            drawRect(tint, Offset.Zero, Size(size.width, size.height))
            drawLayer(source)
        }
        clipRect { drawLayer(strip) }
        drawRect(tint.copy(alpha = .67f))
    } else drawRect(tint)
    drawContent()
}

internal fun toolbarBlur(radius: Float) = BlurEffect(radius, radius, TileMode.Clamp)

// Ask the system compositor to blur behind this window. The existing scrim
// and opaque dialog also work when the device disables cross-window blur.
@Composable
internal fun BlurDialogBackground() {
    if (Build.VERSION.SDK_INT < 31) return
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    val radius = with(LocalDensity.current) { 8.dp.roundToPx() }
    DisposableEffect(window, radius) {
        val flag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        val original = window.attributes
        val previous = original.blurBehindRadius
        val wasEnabled = original.flags and flag != 0
        window.attributes = original.apply {
            flags = flags or flag
            blurBehindRadius = radius
        }
        onDispose {
            window.attributes = window.attributes.apply {
                if (!wasEnabled) flags = flags and flag.inv()
                blurBehindRadius = previous
            }
        }
    }
}

// The final width is used from frame one. Only the vertical clip and opacity change.
@Composable
internal fun Disclosure(open: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(open, Modifier.fillMaxWidth(),
        enter = expandVertically(tween(200), expandFrom = Alignment.Top) + fadeIn(tween(150)),
        exit = shrinkVertically(tween(165), shrinkTowards = Alignment.Top) + fadeOut(tween(120))) {
        Box(Modifier.fillMaxWidth()) { content() }
    }
}
