package io.pocketosc.ui

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal data class MenuAction(
    val label: String,
    val icon: Glyph? = null,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val divider: Boolean = false,
    val destructive: Boolean = false,
    val choose: () -> Unit,
)

/** A shared anchored menu with a separate, opaque rendering path for older devices,
 * reduced transparency and pointer-driven headset panels. */
@Composable
internal fun ActionMenu(
    actions: List<MenuAction>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    width: Dp,
    enabled: Boolean = true,
    anchor: @Composable (() -> Unit) -> Unit,
) {
    if (Build.VERSION.SDK_INT >= 31 && !LocalReduced.current && !LocalDevice.current.headset) {
        GlassKit.Menu(actions, expanded && enabled, onExpandedChange, width, enabled, anchor)
        return
    }
    val colors = MaterialTheme.colorScheme
    Box {
        anchor { if (enabled) onExpandedChange(!expanded) }
        DropdownMenu(expanded && enabled, { onExpandedChange(false) }, modifier = Modifier.width(width),
            shape = RoundedCornerShape(24.dp), containerColor = colors.surface, tonalElevation = 0.dp,
            shadowElevation = 6.dp) {
            for (action in actions) {
                if (action.divider) HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                    thickness = .6.dp, color = colors.outlineVariant)
                val color = when {
                    !action.enabled -> colors.onSurfaceVariant.copy(alpha = .5f)
                    action.checked == true -> colors.primary
                    action.destructive -> colors.error
                    else -> colors.onSurface
                }
                DropdownMenuItem(modifier = Modifier.heightIn(min = if (LocalDevice.current.headset) 52.dp else 44.dp)
                    .semantics { action.checked?.let { selected = it } },
                    enabled = action.enabled, onClick = {
                        onExpandedChange(false)
                        action.choose()
                    }, text = {
                        Text(action.label, style = MaterialTheme.typography.bodyLarge, color = color,
                            fontWeight = if (action.checked == true) FontWeight.SemiBold else FontWeight.Normal,
                            overflow = TextOverflow.Ellipsis, maxLines = 1)
                    }, leadingIcon = if (action.checked != null || action.icon != null) ({
                        val icon = if (action.checked == true) Glyph.Check else action.icon
                        if (icon == null) Spacer(Modifier.size(18.dp)) else Symbol(icon, size = 18.dp, tint = color)
                    }) else null)
            }
        }
    }
}
