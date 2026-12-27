package io.pocketfbt

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.pocketfbt.translation.VoiceTest
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun HoldToSpeak(enabled: Boolean, test: VoiceTest?, start: () -> Boolean,
                        finish: () -> Unit, cancel: () -> Unit, modifier: Modifier = Modifier,
                        tag: String = "holdToSpeak", height: Dp = 60.dp, dictation: Boolean = false) {
    // Updating the label or the result must not restart the active pointer handler.
    val begin by rememberUpdatedState(start)
    val release by rememberUpdatedState(finish)
    val abort by rememberUpdatedState(cancel)
    val busy = test?.busy == true
    val acceptsPress by rememberUpdatedState(enabled && !busy)
    val scope = rememberCoroutineScope()
    val holdTimeout = LocalViewConfiguration.current.longPressTimeoutMillis
    var heldKey by remember { mutableStateOf<Int?>(null) }
    var keyHold by remember { mutableStateOf<Job?>(null) }
    var keyRecording by remember { mutableStateOf(false) }
    var heldPointer by remember { mutableStateOf(false) }
    var cancelArmed by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    val stage = test?.stage
    val recording = stage == VoiceTest.Stage.RECORDING
    val pressing = !busy && (heldKey != null || heldPointer)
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
        return keyRecording.also { keyRecording = false }
    }
    val outline = if (focused && enabled) Modifier.border(2.dp, colors.primary, shape) else Modifier
    Surface(modifier.fillMaxWidth().heightIn(min = height).testTag(tag)
        .semantics(mergeDescendants = true) {
            role = Role.Button
            if (!enabled || busy) disabled()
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
                        keyHold = scope.launch {
                            delay(holdTimeout)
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
        .pointerInput(dictation) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (heldKey != null || !acceptsPress) return@awaitEachGesture
                heldPointer = true
                var started = false
                var released = false
                try {
                    val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    if (!acceptsPress || !begin()) return@awaitEachGesture
                    started = true
                    longPress.consume()
                    if (dictation) {
                        val cancelDistance = 36.dp.toPx()
                        while (true) {
                            val event = awaitPointerEvent()
                            val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (pointer.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                            cancelArmed = down.position.y - pointer.position.y >= cancelDistance
                            pointer.consume()
                            if (!pointer.pressed) {
                                if (!cancelArmed) {
                                    released = true
                                    release()
                                }
                                break
                            }
                        }
                    } else waitForUpOrCancellation()?.let {
                        it.consume()
                        released = true
                        release()
                    }
                } finally {
                    cancelArmed = false
                    heldPointer = false
                    if (started && !released) abort()
                }
            }
        }.then(outline), shape = shape, color = fill, contentColor = foreground) {
        Box(Modifier.padding(horizontal = 10.dp, vertical = if (dictation) 8.dp else 12.dp), contentAlignment = Alignment.Center) {
            Text(when {
                cancelArmed -> "松开取消"
                stage == VoiceTest.Stage.STARTING -> "正在打开麦克风"
                dictation && recording && test?.limitReached == true -> "已到上限 · 松开转文字"
                dictation && recording && heldPointer -> "录音中 · 上滑取消"
                dictation && recording -> "录音中 · 松开转文字"
                recording -> "请说话，松开翻译"
                dictation && stage == VoiceTest.Stage.PROCESSING -> "正在转文字…"
                stage == VoiceTest.Stage.PROCESSING -> "正在试译"
                enabled && pressing -> "继续按住…"
                dictation -> "按住说话"
                else -> "长按说话"
            }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
