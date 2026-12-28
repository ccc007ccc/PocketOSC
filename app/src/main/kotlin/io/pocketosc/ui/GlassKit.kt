package io.pocketosc.ui

import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.neoruaa.glasmio.core.*
import io.github.neoruaa.glasmio.glass.*
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCanvasBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCombinedBackdrop
import io.github.neoruaa.glasmio.icons.*
import io.github.neoruaa.glasmio.ui.*

/**
 * API 31 boundary. Keep Glasmio, its optical renderer and its platform types
 * out of the old Android code path. The application controls all glyph artwork.
 */
@RequiresApi(31)
internal object GlassKit {
    private val resolver = GlasmioIconResolver { name ->
        (when (name) {
            "xmark", "xmark.circle", "xmark.circle.fill" -> Glyph.Close
            "chevron.backward", "chevron.left" -> Glyph.Back
            "chevron.forward", "chevron.right" -> Glyph.Chevron
            "chevron.down" -> Glyph.Down
            "plus" -> Glyph.Add
            "checkmark" -> Glyph.Check
            else -> Glyph.More
        }).vector
    }

    @Composable
    fun Theme(colors: ColorScheme, dark: Boolean, reduce: Boolean, content: @Composable () -> Unit) {
        val glassColors = remember(colors) {
            defaultGlassColors(dark, colors.primary).copy(content = colors.onSurface,
                secondaryContent = colors.onSurfaceVariant, groupedBackground = colors.background,
                elevatedBackground = colors.surface, separator = colors.outlineVariant,
                destructive = colors.error)
        }
        val type = remember { pocketTypography(glasmioTypography()) }
        GlasmioTheme(isDark = dark, colorScheme = colors, colors = glassColors,
            appearance = GlassAppearance(reduceTransparency = reduce), typography = type, letterSpacing = 0.sp) {
            GlasmioIconProvider(resolver = resolver, content = content)
        }
    }

    private val LocalPopupSource = staticCompositionLocalOf<Backdrop?> { null }

    @Composable
    fun Host(body: @Composable () -> Unit, overlay: @Composable BoxScope.() -> Unit) {
        // Page controls must never sample the layer recording the page itself.
        // Only the bars and menus in a separate popup window may read the page.
        GlasmioBackdropHost(modifier = Modifier.fillMaxSize(), sampledContent = { page ->
            GlasmioBackdropHost(sampledColor = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalPopupSource provides page) { body() }
            }
        }, overlayContent = { page ->
            CompositionLocalProvider(LocalPopupSource provides page) { overlay() }
        })
    }

    @Composable
    fun Capsule(modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
        GlassSurface(modifier = modifier, shape = CircleShape, content = content)
    }

    @Composable
    fun Menu(actions: List<MenuAction>, expanded: Boolean, onExpandedChange: (Boolean) -> Unit,
             width: Dp, enabled: Boolean, anchor: @Composable (() -> Unit) -> Unit) {
        CompositionLocalProvider(LocalGlassAppearance provides LocalGlassAppearance.current.copy(glassDiffusion = .27f)) {
            MenuContent(actions, expanded, onExpandedChange, width, enabled, anchor)
        }
    }

    @Composable
    private fun MenuContent(actions: List<MenuAction>, expanded: Boolean, onExpandedChange: (Boolean) -> Unit,
                            width: Dp, enabled: Boolean, anchor: @Composable (() -> Unit) -> Unit) {
        // White cards clip near the top of the light glass filter. Give the
        // sampled page some headroom before refraction, keeping the rim bright.
        val page = LocalPopupSource.current ?: LocalBlurBackdrop.current
        val source = if (LocalGlassColors.current.isDark) page else
            rememberCombinedBackdrop(page, rememberCanvasBackdrop(Color(0x25162f3a)))
        GlasmioMenu(
            expanded = expanded, onExpandedChange = onExpandedChange,
            backdrop = source,
            itemCount = actions.size, separatorCount = actions.count { it.divider },
            menuWidth = width, anchorEnabled = enabled, anchor = anchor, exportChildBackdrop = false,
        ) { backdrop, close ->
            val scroll = rememberScrollState()
            val colors = LocalGlassColors.current
            Column(Modifier.verticalScroll(scroll, enabled = scroll.maxValue > 0)) {
                for (action in actions) {
                    if (action.divider) GlasmioMenuSeparator()
                    val tint = if (action.checked == true) colors.accent else colors.content
                    CompositionLocalProvider(LocalGlassColors provides colors.copy(content = tint)) {
                        GlasmioMenuItem(
                            title = action.label, checked = action.checked, backdrop = backdrop,
                            modifier = if (action.checked == true) Modifier.background(
                                colors.accent.copy(alpha = .09f), CircleShape) else Modifier,
                            destructive = action.destructive, enabled = action.enabled,
                            fontWeight = if (action.checked == true) FontWeight.SemiBold else FontWeight.Normal,
                            icon = action.icon?.let { icon -> {
                                Symbol(icon, size = 18.dp, tint = if (action.destructive) colors.destructive else tint)
                            } },
                            onClick = { close(); action.choose() }
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun Segments(labels: List<String>, selected: Int, enabled: Boolean, choose: (Int) -> Unit) {
        GlasmioSegmentedControl(items = labels.mapIndexed { i, item -> i to item },
            selected = selected, onSelected = choose, height = 40.dp, enabled = enabled,
            modifier = Modifier.fillMaxWidth())
    }

    @Composable
    fun Toggle(checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
        GlasmioSwitch(checked = checked, onCheckedChange = change, enabled = enabled, onTintColor = Color(0xff07866a))
    }

    @Composable
    fun Bubble(text: String, modifier: Modifier) {
        GlasmioMessageBubble(outgoing = true, modifier = modifier, color = Color(0xff007963),
            contentColor = Color.White) { Text(text, style = MaterialTheme.typography.bodyLarge) }
    }

    @Composable
    fun Modal(shape: Shape, content: @Composable BoxScope.() -> Unit) {
        // The dialog has a separate Compose owner. Glasmio maps its layer to the page in screen coordinates.
        val page = LocalPopupSource.current ?: LocalBlurBackdrop.current
        CompositionLocalProvider(LocalGlassAppearance provides LocalGlassAppearance.current.copy(glassDiffusion = .34f)) {
            GlasmioSheetSurface(backdrop = page, shape = shape, applyDragScale = false,
                interactive = false, glassFraction = 1f, content = content)
        }
    }
}
