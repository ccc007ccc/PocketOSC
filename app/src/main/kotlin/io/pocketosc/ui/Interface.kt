package io.pocketosc.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pocketosc.R

internal val LocalToolHeaderInset = staticCompositionLocalOf { 0.dp }
internal val LocalToolBottomInset = staticCompositionLocalOf { 0.dp }
internal val LocalOpenModels = staticCompositionLocalOf<(ModelSection) -> Unit> { {} }
internal val LocalOpenPhrases = staticCompositionLocalOf<() -> Unit> { {} }
internal val LocalOpenExtensions = staticCompositionLocalOf<() -> Unit> { {} }
internal enum class ModelSection { VOICE, BODY, RUNTIMES }

@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface.copy(alpha = if (LocalGlassPanel.current) .80f else 1f),
        contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(content = content)
    }
}

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Group {
        Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content)
    }
}

@Composable
internal fun SectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(start = 12.dp, top = 5.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun Note(text: String, error: Boolean = false) {
    Text(text, fontSize = 12.sp, lineHeight = 17.sp,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun StatusNote(text: String, error: Boolean = false) {
    if (text.isNotBlank()) Note(notice(text), error)
}

@Composable
internal fun GlyphTile(glyph: Glyph, color: Color = MaterialTheme.colorScheme.primary) {
    Box(Modifier.size(34.dp).background(color, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        Symbol(glyph, size = 21.dp, tint = Color.White)
    }
}

@Composable
internal fun RowDivider(icon: Boolean = false) {
    HorizontalDivider(Modifier.padding(start = if (icon) 62.dp else 16.dp),
        thickness = .6.dp, color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun ActionRow(title: String, modifier: Modifier = Modifier, subtitle: String = "", value: String = "",
                       icon: Glyph? = null, tint: Color = Color(0xff00856e), enabled: Boolean = true,
                       onClick: (() -> Unit)? = null, notice: Boolean = false,
                       trailing: (@Composable () -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val tap = if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    Row(modifier.fillMaxWidth().then(tap).heightIn(min = if (LocalDevice.current.headset) 64.dp else 52.dp)
        .padding(horizontal = 15.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (icon != null) GlyphTile(icon, tint)
        ActionLabels(Modifier.weight(1f), title, subtitle, value, enabled)
        if (trailing != null) trailing()
        else {
            if (notice) NoticeDot()
            if (onClick != null) Symbol(Glyph.Chevron, size = 16.dp, tint = colors.outline)
        }
    }
}

@Composable
internal fun NoticeDot(modifier: Modifier = Modifier) {
    Spacer(modifier.size(8.dp).background(MaterialTheme.colorScheme.error, CircleShape))
}

/** Measure both labels at the actual font scale. A long value moves below
 * the label instead of forcing a translated title into a sliver of the row. */
@Composable
private fun ActionLabels(modifier: Modifier, title: String, subtitle: String, value: String, enabled: Boolean) {
    val colors = MaterialTheme.colorScheme
    val labels: @Composable ColumnScope.() -> Unit = {
        Text(title, color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
            fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
        if (subtitle.isNotBlank()) Note(subtitle)
    }
    val spacing = Arrangement.spacedBy(3.dp)
    if (value.isBlank()) {
        Column(modifier, verticalArrangement = spacing, content = labels)
        return
    }
    Layout(modifier = modifier, content = {
        Column(verticalArrangement = spacing, content = labels)
        Text(value, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp,
            lineHeight = 16.sp, color = colors.onSurfaceVariant)
    }) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val label = children[0].measure(loose)
        val detail = children[1].measure(loose)
        val required = label.width + 12.dp.roundToPx() + detail.width
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else required
        val inline = required <= width
        val height = if (inline) maxOf(label.height, detail.height)
            else label.height + 3.dp.roundToPx() + detail.height
        layout(width, height) {
            label.placeRelative(0, if (inline) (height - label.height) / 2 else 0)
            detail.placeRelative(if (inline) width - detail.width else 0,
                if (inline) (height - detail.height) / 2 else height - detail.height)
        }
    }
}

@Composable
internal fun ChoiceRow(title: String, selected: Boolean, enabled: Boolean = true, choose: () -> Unit) {
    ActionRow(title, Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = choose),
        enabled = enabled) {
        if (selected) Symbol(Glyph.Check, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun ToggleRow(title: String, checked: Boolean, subtitle: String = "", icon: Glyph? = null,
                       enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    ActionRow(title, Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        subtitle = subtitle, icon = icon, enabled = enabled) {
        Box(Modifier.clearAndSetSemantics { }) {
            if (Build.VERSION.SDK_INT >= 31 && !LocalDevice.current.headset && !LocalReduced.current)
                GlassKit.Toggle(checked, enabled, onChange)
            else Switch(checked, onCheckedChange = null, enabled = enabled)
        }
    }
}

@Composable
internal fun StatusPill(text: String, active: Boolean = true, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val tint = when { error -> colors.error; active -> colors.primary; else -> colors.onSurfaceVariant }
    Row(Modifier.background(tint.copy(alpha = .11f), CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.size(6.dp).background(tint, CircleShape))
        Text(text, color = tint, style = MaterialTheme.typography.labelMedium, maxLines = 1,
            overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun Segments(labels: List<String>, selected: Int, enabled: Boolean = true, choose: (Int) -> Unit) {
    if (Build.VERSION.SDK_INT >= 31 && !LocalDevice.current.headset && !LocalReduced.current) {
        GlassKit.Segments(labels, selected, enabled, choose)
    } else Row(Modifier.fillMaxWidth().selectableGroup().background(MaterialTheme.colorScheme.surfaceVariant,
        CircleShape).padding(4.dp)) {
        labels.forEachIndexed { index, item ->
            val fill by animateColorAsState(if (index == selected) MaterialTheme.colorScheme.surface else Color.Transparent)
            Box(Modifier.weight(1f).clip(CircleShape).background(fill).selectable(selected == index,
                enabled = enabled, role = Role.RadioButton, onClick = { choose(index) })
                .heightIn(min = if (LocalDevice.current.headset) 48.dp else 36.dp), contentAlignment = Alignment.Center) {
                Text(item, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (index == selected) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun RoundButton(icon: Glyph, description: String, modifier: Modifier = Modifier,
                         active: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val tint = if (active) colors.primary else colors.onSurface
    val hover = if (focused || hovered || pressed) tint.copy(alpha = .14f) else Color.Transparent
    Box(modifier.size(if (LocalDevice.current.headset) 52.dp else 44.dp).clip(CircleShape)
        .background(hover).clickable(source, null, enabled, role = Role.Button, onClick = onClick)
        .hoverable(source, enabled), contentAlignment = Alignment.Center) {
        Symbol(icon, description = description, size = 21.dp, tint = if (enabled) tint else colors.outline)
    }
}

@Composable
internal fun GlassPill(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    if (Build.VERSION.SDK_INT >= 31 && !LocalReduced.current) GlassKit.Capsule(modifier, content)
    else Box(modifier.background(MaterialTheme.colorScheme.surface, CircleShape)
        .border(.6.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
        contentAlignment = Alignment.Center, content = content)
}

@Composable
internal fun PrimaryAction(title: String, modifier: Modifier = Modifier, enabled: Boolean = true,
                            icon: Glyph? = null, stop: Boolean = false, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Button(onClick = action, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 50.dp),
        shape = CircleShape, colors = if (stop) ButtonDefaults.buttonColors(containerColor = colors.error,
            contentColor = colors.onError) else ButtonDefaults.buttonColors()) {
        if (icon != null) {
            Symbol(icon, size = 19.dp)
            Spacer(Modifier.width(7.dp))
        }
        Text(title, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun SheetHeader(title: String, close: () -> Unit, back: (() -> Unit)? = null) {
    Box(Modifier.fillMaxWidth().zIndex(1f).padding(horizontal = 12.dp, vertical = 6.dp).heightIn(min = 46.dp),
        contentAlignment = Alignment.Center) {
        Text(title, Modifier.padding(horizontal = 48.dp).semantics { heading() },
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
        if (back != null) RoundButton(Glyph.Back, stringResource(R.string.action_back),
            Modifier.align(Alignment.CenterStart).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
            onClick = back)
        RoundButton(Glyph.Close, stringResource(R.string.action_close),
            Modifier.align(Alignment.CenterEnd).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
            onClick = close)
    }
}

@Composable
internal fun PocketSheet(title: String, close: () -> Unit, secure: Boolean = false,
                         content: @Composable ColumnScope.() -> Unit) {
    PocketModal(close, secure = secure) { dismiss ->
        SheetHeader(title, dismiss)
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 6.dp, end = 16.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
    }
}

/** Scrollable columns leave space behind both floating bars. */
@Composable
internal fun ToolColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxHeight().verticalScroll(rememberScrollState())
        .padding(top = LocalToolHeaderInset.current + 8.dp, bottom = LocalToolBottomInset.current + 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
}
