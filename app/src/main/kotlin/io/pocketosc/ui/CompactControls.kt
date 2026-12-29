package io.pocketosc.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun CompactSwitch(label: String, checked: Boolean, enabled: Boolean = true, dense: Boolean = false,
                           toggle: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    CompactControl(checked, enabled, Modifier, source, {
        toggleable(checked, source, indication = null, enabled = enabled, role = Role.Switch, onValueChange = { toggle() })
    }, dense = dense) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
internal fun CompactChoice(label: String, selected: Boolean, modifier: Modifier = Modifier,
                           enabled: Boolean = true, onClick: () -> Unit) {
    CompactChoice(selected, modifier, enabled, onClick = onClick) {
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun CompactChoice(selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true,
                           alignment: Alignment = Alignment.Center, onClick: () -> Unit,
                           content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    CompactControl(selected, enabled, modifier, source, {
        selectable(selected, source, indication = null, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    }, alignment, content = content)
}

@Composable
internal fun CompactAction(label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
                           onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val colors = MaterialTheme.colorScheme
    CompactControl(false, enabled, modifier, source, {
        clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
    }, idleFill = if (pressed && enabled) colors.secondaryContainer else compactIdleFill()) { Text(label) }
}

@Composable
private fun compactIdleFill(): Color = MaterialTheme.colorScheme.run {
    lerp(surfaceContainerHighest, surface, .28f)
}

@Composable
private fun CompactControl(active: Boolean, enabled: Boolean, modifier: Modifier,
                           source: MutableInteractionSource,
                           interaction: Modifier.() -> Modifier, alignment: Alignment = Alignment.Center,
                           idleFill: Color = compactIdleFill(), dense: Boolean = false,
                           content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val headset = LocalDevice.current.headset
    val focused by source.collectIsFocusedAsState()
    val hovered by source.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)
    val activeFill = if (LocalNight.current) colors.inversePrimary else colors.primary
    val baseFill = if (active) activeFill else idleFill
    val fill by animateColorAsState(
        if (enabled && hovered) lerp(baseFill, if (active) Color.White else colors.primary, .12f) else baseFill,
        tween(180), label = "Compact control fill"
    )
    val foreground by animateColorAsState(
        (if (active) Color.White else colors.onSurface).copy(alpha = if (enabled) 1f else .55f),
        tween(180), label = "Compact control text"
    )
    val focusRing = if (focused && enabled) Modifier.border(2.dp, if (active) Color.White else colors.primary, shape)
                    else Modifier
    Box(modifier.sizeIn(minWidth = if (dense && !headset) 40.dp else 48.dp, minHeight = if (headset) 48.dp else 32.dp)
        .clip(shape).background(fill).then(focusRing).interaction()
        .hoverable(source, enabled)
        .padding(horizontal = if (dense) 5.dp else 10.dp, vertical = 5.dp), contentAlignment = alignment) {
        CompositionLocalProvider(LocalContentColor provides foreground) {
            ProvideTextStyle(MaterialTheme.typography.labelMedium, content)
        }
    }
}
