package io.pocketosc.ui

import android.os.Build
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.launch

internal val LocalGlassPanel = staticCompositionLocalOf { false }
internal enum class ModalSize { CONTENT, LIBRARY, ALERT }

/**
 * A stable window owns the material and motion. The only dismissal drag target is the grip.
 * Tabs and lists never participate in a sheet's position or full-screen transition.
 */
@Composable
internal fun PocketModal(
    close: () -> Unit,
    size: ModalSize = ModalSize.CONTENT,
    secure: Boolean = false,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.(() -> Unit) -> Unit,
) {
    val alert = size == ModalSize.ALERT
    val opening = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val latestClose by rememberUpdatedState(close)
    var closing by remember { mutableStateOf(false) }
    fun dismiss() {
        if (closing) return
        closing = true
        scope.launch {
            opening.animateTo(0f, tween(160))
            latestClose()
            // A nested editor may handle Back by showing its parent in the same window.
            withFrameNanos { }
            closing = false
            opening.animateTo(1f, tween(220))
        }
    }
    Dialog(onDismissRequest = onBack ?: ::dismiss, properties = DialogProperties(
        securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.setDimAmount(0f)
            window?.setWindowAnimations(0)
            onDispose { }
        }
        LaunchedEffect(Unit) { opening.animateTo(1f, tween(if (alert) 200 else 290)) }
        val glass = Build.VERSION.SDK_INT >= 31 && !LocalReduced.current && !LocalQuestWindow.current
        val dark = LocalNight.current
        val dim = if (dark) .45f else .24f
        val shape = RoundedCornerShape(if (alert) 27.dp else 33.dp)
        var drag by remember { mutableFloatStateOf(0f) }
        val back = remember { Animatable(0f) }
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = dim * opening.value) }) {
            Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { dismiss() } })
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                val centered = alert || maxWidth >= 650.dp || LocalQuestWindow.current
                val compact = maxHeight < 440.dp
                val padding = if (compact) 6.dp else if (alert) 22.dp else 12.dp
                val limit = (maxHeight - padding * 2).coerceAtLeast(0.dp)
                val available = if (compact || alert) limit else minOf(limit, maxHeight * .91f, 890.dp)
                val height = if (size == ModalSize.LIBRARY) Modifier.height(available)
                    else Modifier.heightIn(max = available)
                val placement = Modifier.align(if (centered) Alignment.Center else Alignment.BottomCenter)
                    .padding(padding).widthIn(max = if (alert) 410.dp else 590.dp).fillMaxWidth()
                    .then(height)
                    .graphicsLayer {
                        val progress = opening.value
                        alpha = progress
                        translationY = drag + back.value + (1f - progress) * this.size.height * if (centered) .06f else .24f
                        val scale = 1f - (1f - progress) * if (centered) .06f else .035f
                        scaleX = scale
                        scaleY = scale
                    }
                    // Catch taps in the panel's own padding without intercepting any child gestures.
                    .pointerInput(Unit) { }
                Box(placement, propagateMinConstraints = true) {
                    val panel: @Composable BoxScope.() -> Unit = {
                        CompositionLocalProvider(LocalGlassPanel provides glass,
                            LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                            Column(Modifier.fillMaxWidth().then(height).clip(shape)) {
                                if (!centered && !compact) {
                                    val threshold = with(androidx.compose.ui.platform.LocalDensity.current) { 72.dp.toPx() }
                                    Box(Modifier.fillMaxWidth().height(19.dp)
                                        .draggable(rememberDraggableState { delta -> drag = (drag + delta).coerceAtLeast(0f) },
                                            orientation = Orientation.Vertical, onDragStopped = { velocity ->
                                                if (drag >= threshold || velocity > threshold * 12f) dismiss()
                                                else {
                                                    back.snapTo(drag)
                                                    drag = 0f
                                                    back.animateTo(0f, tween(150))
                                                }
                                            }), contentAlignment = Alignment.Center) {
                                        Spacer(Modifier.size(39.dp, 4.dp).background(
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = .24f), CircleShape))
                                    }
                                }
                                content(::dismiss)
                            }
                        }
                    }
                    if (Build.VERSION.SDK_INT >= 31 && glass) GlassKit.Modal(shape, panel)
                    else Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background, shape),
                        propagateMinConstraints = true, content = panel)
                }
            }
        }
    }
}

/** Confirmations share the same material and keep actions reachable with long content. */
@Composable
internal fun PocketAlert(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: @Composable () -> Unit,
) {
    PocketModal(onDismissRequest, ModalSize.ALERT) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) ProvideTextStyle(MaterialTheme.typography.titleLarge, title)
            Box(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium, text)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                dismissButton?.invoke()
                confirmButton()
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
