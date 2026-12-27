package io.pocketfbt

import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.neoruaa.glasmio.core.*
import io.github.neoruaa.glasmio.glass.*
import io.github.neoruaa.glasmio.icons.*
import io.github.neoruaa.glasmio.ui.*

/**
 * API 31 boundary. Keep Glasmio, its optical renderer and its platform types
 * out of the old Android code path. The application controls all glyph artwork.
 */
@RequiresApi(31)
internal object GlassKit {
    private val symbols = mapOf(
        Page.TEXT to SfSymbol.SquareStack, Page.CAPTIONS to SfSymbol.Waveform,
        Page.QUEST to SfSymbol.RadioWaves, Page.TRACKING to SfSymbol.PersonFilled,
        Page.SETTINGS to SfSymbol.Settings
    )
    private val resolver = GlasmioIconResolver { name ->
        val icon = symbols.entries.firstOrNull { it.value.systemName == name }?.key?.glyph
        (icon ?: when (name) {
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
        val type = remember { glasmioTypography().let {
            it.copy(labelMedium = it.labelMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                labelLarge = it.labelLarge.copy(fontSize = 15.sp, lineHeight = 20.sp))
        } }
        GlasmioTheme(isDark = dark, colorScheme = colors, colors = glassColors,
            appearance = GlassAppearance(reduceTransparency = reduce), typography = type, letterSpacing = 0.sp) {
            GlasmioIconProvider(resolver = resolver, content = content)
        }
    }

    @Composable
    fun Host(body: @Composable () -> Unit, overlay: @Composable BoxScope.() -> Unit) {
        GlasmioBackdropHost(modifier = Modifier.fillMaxSize(), sampledContent = { body() },
            overlayContent = { overlay() })
    }

    @Composable
    fun Capsule(modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
        GlassSurface(modifier = modifier, shape = CircleShape, content = content)
    }

    @Composable
    fun Navigation(selected: Page, choose: (Page) -> Unit, modifier: Modifier) {
        val items = Page.entries.map { page ->
            GlasmioTabItem(page, stringResource(page.label), symbols.getValue(page))
        }
        GlasmioNavigationBar(items = items, selectedKey = selected, onSelected = choose, onExpand = {},
            compactProgress = remember { mutableFloatStateOf(0f) }, compactSize = 56.dp, modifier = modifier)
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
            contentColor = Color.White) { Text(text) }
    }

    @Composable
    fun Sheet(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
        GlasmioBottomSheet(onDismissRequest = close, fitContent = true, title = title) {
            SheetHeader(title, close)
            content()
        }
    }
}
