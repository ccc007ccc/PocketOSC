package io.pocketosc.ui

import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider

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
