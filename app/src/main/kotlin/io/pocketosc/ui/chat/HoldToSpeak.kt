package io.pocketosc.ui.chat

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.KeyEvent as AndroidKeyEvent
import android.view.View
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.pocketosc.R
import io.pocketosc.translation.VoiceDictation
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Respect Android's touch feedback preference. No vibration permission or private audio is needed. */
internal fun View.dictationFeedback(cue: VoiceDictation.Cue) {
    val modern = Build.VERSION.SDK_INT >= 30
    performHapticFeedback(when (cue) {
        VoiceDictation.Cue.LISTENING -> HapticFeedbackConstants.LONG_PRESS
        VoiceDictation.Cue.RELEASED -> if (modern) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.VIRTUAL_KEY_RELEASE
        VoiceDictation.Cue.CANCELLED -> if (modern) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.VIRTUAL_KEY
        VoiceDictation.Cue.WARNING -> HapticFeedbackConstants.CLOCK_TICK
        VoiceDictation.Cue.FAILED -> if (modern) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
    })
}

@Composable
internal fun HoldToSpeak(enabled: Boolean, test: VoiceDictation?, start: () -> Boolean,
                        finish: () -> Unit, cancel: () -> Unit, modifier: Modifier = Modifier,
                        tag: String = "holdToSpeak", height: Dp = 60.dp,
                        live: Boolean = false, auto: Boolean = false, online: Boolean = false) {
    // Updating the label or the result must not restart the active pointer handler.
    val begin by rememberUpdatedState(start)
    val release by rememberUpdatedState(finish)
    val abort by rememberUpdatedState(cancel)
    val busy = test?.busy == true
    val acceptsPress by rememberUpdatedState(enabled && !busy)
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val holdTimeout = LocalViewConfiguration.current.longPressTimeoutMillis
    var heldKey by remember { mutableStateOf<Int?>(null) }
    var keyHold by remember { mutableStateOf<Job?>(null) }
    var keyRecording by remember { mutableStateOf(false) }
    var heldPointer by remember { mutableStateOf(false) }
    var confirming by remember(live, auto, online) { mutableStateOf(false) }
    var assisted by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf(false) }
    var cancelArmed by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    val stage = test?.stage
    val recording = stage == VoiceDictation.Stage.RECORDING
    val pressing = !busy && waiting
    val fill by animateColorAsState(when {
        cancelArmed -> colors.errorContainer
        recording -> colors.tertiaryContainer
        !enabled || busy -> colors.surfaceContainerHigh
        pressing || focused || hovered -> colors.primaryContainer
        else -> colors.primary
    }, label = "Voice button fill")
    val foreground by animateColorAsState(when {
        cancelArmed -> colors.onErrorContainer
        recording -> colors.onTertiaryContainer
        !enabled || busy -> colors.onSurfaceVariant
        pressing || focused || hovered -> colors.onPrimaryContainer
        else -> colors.onPrimary
    }, label = "Voice button text")
    fun clearKey(): Boolean {
        keyHold?.cancel()
        keyHold = null
        heldKey = null
        waiting = false
        return keyRecording.also { keyRecording = false }
    }
    // A window change can swallow the physical key-up. Do not let a stale press
    // block subsequent touch input, or complete a later dictation session.
    LaunchedEffect(enabled, test) {
        if (!enabled && heldKey != null && clearKey()) abort()
        if (!enabled && assisted) abort()
        if (!enabled || test != null) confirming = false
        if (!enabled || test == null) assisted = false
    }
    // Accessibility services cannot hold a pointer between two actions. Only an
    // explicit, named action starts this mode. A regular tap still never records.
    val startLabel = (if (online) stringResource(R.string.chat_cloud_speech) + " · " else "") + stringResource(when {
        live && auto -> R.string.dictation_start_both
        live -> R.string.dictation_start_live
        auto -> R.string.dictation_start_auto
        else -> R.string.dictation_start
    })
    val confirmLabel = stringResource(R.string.dictation_confirm, startLabel)
    val finishLabel = stringResource(if (auto) R.string.dictation_end_auto else R.string.dictation_end)
    val cancelLabel = stringResource(R.string.dictation_abort)
    val active by rememberUpdatedState(test)
    fun endAssisted(cancelled: Boolean): Boolean {
        if (!assisted || test == null || active !== test || !test.isHeld) return false
        assisted = false
        if (cancelled) abort() else release()
        return true
    }
    val outline = if (focused && enabled) Modifier.border(2.dp, colors.primary, shape) else Modifier
    Surface(modifier.fillMaxWidth().heightIn(min = height).testTag(tag)
        .semantics(mergeDescendants = true) {
            role = Role.Button
            when {
                !enabled -> disabled()
                assisted && test?.isHeld == true -> {
                    onClick(label = finishLabel) { endAssisted(false) }
                    customActions = listOf(CustomAccessibilityAction(cancelLabel) { endAssisted(true) })
                }
                busy || heldPointer || heldKey != null -> disabled()
                confirming -> {
                    liveRegion = LiveRegionMode.Polite
                    onClick(label = startLabel) {
                        if (!confirming || heldPointer || heldKey != null || !acceptsPress) false
                        else {
                            confirming = false
                            assisted = begin()
                            true
                        }
                    }
                    customActions = listOf(CustomAccessibilityAction(cancelLabel) { confirming = false; true })
                }
                else -> customActions = listOf(CustomAccessibilityAction(startLabel) {
                    if (assisted || heldPointer || heldKey != null || !acceptsPress) false
                    else { confirming = true; true }
                })
            }
        }
        .onFocusChanged {
            focused = it.isFocused
            if (!focused && heldKey != null && clearKey()) abort()
        }.onPreviewKeyEvent { event ->
            val key = event.nativeKeyEvent
            if (key.keyCode != AndroidKeyEvent.KEYCODE_ENTER && key.keyCode != AndroidKeyEvent.KEYCODE_NUMPAD_ENTER &&
                key.keyCode != AndroidKeyEvent.KEYCODE_DPAD_CENTER && key.keyCode != AndroidKeyEvent.KEYCODE_BUTTON_A &&
                key.keyCode != AndroidKeyEvent.KEYCODE_SPACE) return@onPreviewKeyEvent false
            when (key.action) {
                AndroidKeyEvent.ACTION_DOWN -> {
                    if (key.repeatCount == 0 && heldKey == null && !heldPointer && acceptsPress) {
                        heldKey = key.keyCode
                        waiting = true
                        keyHold = scope.launch {
                            delay(holdTimeout)
                            waiting = false
                            if (acceptsPress) keyRecording = begin()
                        }
                    }
                }
                AndroidKeyEvent.ACTION_UP -> if (heldKey == key.keyCode && clearKey()) {
                    if (key.isCanceled) abort() else release()
                }
            }
            true
        }.focusable(enabled = enabled, interactionSource = interaction).hoverable(interaction, enabled)
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (heldKey != null || !acceptsPress) return@awaitEachGesture
                heldPointer = true
                waiting = true
                var started = false
                var released = false
                try {
                    val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    waiting = false
                    if (!acceptsPress || !begin()) return@awaitEachGesture
                    started = true
                    longPress.consume()
                    val cancelDistance = 36.dp.toPx()
                    val returnDistance = 28.dp.toPx()
                    while (true) {
                        val event = awaitPointerEvent()
                        val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (pointer.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                        val distance = down.position.y - pointer.position.y
                        val armed = distance >= if (cancelArmed) returnDistance else cancelDistance
                        if (armed != cancelArmed) {
                            cancelArmed = armed
                            view.performHapticFeedback(if (armed) HapticFeedbackConstants.VIRTUAL_KEY
                                else HapticFeedbackConstants.CLOCK_TICK)
                        }
                        pointer.consume()
                        if (!pointer.pressed) {
                            if (!cancelArmed) {
                                released = true
                                release()
                            }
                            break
                        }
                    }
                } finally {
                    cancelArmed = false
                    heldPointer = false
                    waiting = false
                    if (started && !released) abort()
                }
            }
        }.then(outline), shape = shape, color = fill, contentColor = foreground) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            if (recording && !cancelArmed) {
                val ink = foreground
                Canvas(Modifier.size(22.dp)) {
                    val value = test.level.coerceIn(0f, 1f)
                    for (i in 0..4) {
                        val x = (i + 1) * size.width / 6f
                        val h = size.height * (.07f + value * when (i) { 1 -> .28f; 2 -> .4f; 3 -> .21f; else -> .12f })
                        drawLine(ink, Offset(x, center.y - h), Offset(x, center.y + h), 2.dp.toPx(), StrokeCap.Round)
                    }
                }
                Spacer(Modifier.width(5.dp))
            }
            Text(if (confirming) confirmLabel else if (assisted) finishLabel else stringResource(when {
                cancelArmed -> R.string.chat_abandon
                stage == VoiceDictation.Stage.STARTING -> R.string.chat_hearing
                recording && heldPointer && live -> R.string.dictation_holding_live
                recording && heldPointer && auto -> R.string.dictation_holding_auto
                recording && heldPointer -> R.string.chat_listening
                recording && live -> R.string.dictation_key_live
                recording && auto -> R.string.dictation_key_auto
                recording -> R.string.chat_release
                stage == VoiceDictation.Stage.PROCESSING -> R.string.chat_converting
                enabled && pressing -> R.string.chat_holding
                enabled && live -> R.string.dictation_press_live
                enabled && auto -> R.string.dictation_press_auto
                else -> R.string.chat_hold
            }), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
