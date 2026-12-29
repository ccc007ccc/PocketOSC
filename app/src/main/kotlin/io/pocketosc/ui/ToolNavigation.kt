package io.pocketosc.ui

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pocketosc.MainActivity
import io.pocketosc.Page
import io.pocketosc.PocketSession
import io.pocketosc.ui.captions.GameVoicePage
import io.pocketosc.ui.chat.ChatPage
import io.pocketosc.ui.quest.MonitorPage
import io.pocketosc.ui.settings.SettingsPage
import io.pocketosc.ui.tracking.TrackingPage
import kotlin.math.abs

internal val NavInset = 5.dp

@Composable
internal fun ToolNavigation(tools: PocketSession, motion: ToolPager, rail: Boolean,
                            modifier: Modifier = Modifier, inHeader: Boolean = false) {
    val ui = tools.ui
    val colors = MaterialTheme.colorScheme
    val headset = LocalDevice.current.headset
    val focus = LocalFocusManager.current
    val choose: (Page) -> Unit = { next ->
        if (next != ui.page) {
            focus.clearFocus(force = true)
            ui.page = next
        }
    }
    val frame = when {
        inHeader -> modifier.fillMaxWidth()
        rail -> modifier.padding(start = 8.dp).width(82.dp).verticalScroll(rememberScrollState()).padding(vertical = 10.dp)
        else -> modifier.padding(start = 12.dp, end = 12.dp, bottom = 9.dp).widthIn(max = 560.dp).fillMaxWidth()
    }
    val glass = !headset && !LocalReduced.current && Build.VERSION.SDK_INT >= 33
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val drag = remember(motion, rtl) { TabDrag(motion, rtl) }
    val tabs: @Composable (Modifier, State<Float>?) -> Unit = { layer, lens ->
        val group = if (lens == null) layer.selectableGroup() else layer
        val items = group.fillMaxWidth().padding(NavInset).then(
            if (glass) Modifier else Modifier.indicator(motion, colors.primaryContainer, rail)
        )
        if (rail) {
            Column(items) {
                Page.entries.forEach { page -> NavItem(motion, page, Modifier.fillMaxWidth(), choose, lens,
                    page == Page.SETTINGS && tools.settingsNotices.hasAny) }
            }
        } else {
            val gesture = if (lens != null || headset) Modifier else Modifier
                .onSizeChanged { drag.width = it.width }
                .draggable(drag, Orientation.Horizontal, onDragStarted = { drag.start(it.x) })
            Row(items.then(gesture), verticalAlignment = Alignment.CenterVertically) {
                Page.entries.forEach { page -> NavItem(motion, page, Modifier.weight(1f), choose, lens,
                    page == Page.SETTINGS && tools.settingsNotices.hasAny) }
            }
        }
    }
    if (Build.VERSION.SDK_INT >= 33 && glass) GlassNavigation(frame, motion, rail, tabs)
    else if (headset) Surface(frame, shape = CircleShape, shadowElevation = 3.dp, color = colors.surface) { tabs(Modifier, null) }
    else GlassPill(frame) { tabs(Modifier, null) }
}

/** One capsule on both axes. Draw-time reads avoid remeasuring five items per frame. */
private fun Modifier.indicator(motion: ToolPager, color: Color, vertical: Boolean) = drawBehind {
    val count = Page.entries.size
    val at = motion.position
    val index = if (!vertical && layoutDirection == LayoutDirection.Rtl) count - 1 - at else at
    val slot = (if (vertical) size.height else size.width) / count
    val start = slot * index
    val extent = if (vertical) Size(size.width, slot) else Size(slot, size.height)
    drawRoundRect(color, if (vertical) Offset(0f, start) else Offset(start, 0f), extent,
        cornerRadius = CornerRadius(extent.minDimension / 2))
}

@Composable
private fun NavItem(motion: ToolPager, page: Page, modifier: Modifier, choose: (Page) -> Unit,
                    lens: State<Float>?, notice: Boolean) {
    val colors = MaterialTheme.colorScheme
    if (lens != null) {
        NavArtwork(page, modifier.graphicsLayer {
            scaleX = 1f + .16f * lens.value
            scaleY = scaleX
        }, colors.primary, notice)
        return
    }
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) .94f else 1f, tween(105), label = "Navigation press")
    val selected = motion.state.currentPage == page.ordinal
    val weight by remember(motion, page) { derivedStateOf { motion.emphasis(page.ordinal) } }
    val tint = lerp(colors.onSurface, colors.primary, weight)
    val shape = CircleShape
    NavArtwork(page, modifier.clip(shape).background(if (hovered) colors.primary.copy(alpha = .08f) else Color.Transparent)
        .then(if (focused) Modifier.border(2.dp, colors.primary, shape) else Modifier)
        .selectable(selected, source, null, role = Role.Tab, onClick = { choose(page) }).hoverable(source)
        .graphicsLayer { scaleX = press; scaleY = press }, tint, notice)
}

@Composable
private fun NavArtwork(page: Page, modifier: Modifier, tint: Color, notice: Boolean) {
    Box(modifier.heightIn(min = if (LocalDevice.current.headset) 66.dp else 50.dp).padding(vertical = 4.dp),
        contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.TopEnd) {
                Symbol(page.glyph, tint = tint, size = 23.dp)
                if (notice) NoticeDot(Modifier.offset(x = 3.dp, y = (-1).dp))
            }
            Spacer(Modifier.height(1.dp))
            Text(stringResource(page.label), color = tint, fontSize = 11.sp, lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ToolPages(activity: MainActivity, pager: PagerState, wide: Boolean, margin: Dp, openTarget: () -> Unit,
                      openWeb: () -> Unit, protectScreen: () -> Unit, network: NetworkAccess) {
    val tools = activity.tools
    // While previewing distant tabs, keep live camera and dictation owners attached.
    val retainPages = activity.ui.cameraOpen || tools.dictation != null
    // Pager clips at its viewport. Keep the card margins inside each page so
    // shadows can fade naturally on both sides, including while the IME is open.
    HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(),
        userScrollEnabled = !LocalDevice.current.headset,
        beyondViewportPageCount = if (retainPages) Page.entries.lastIndex else 0) { index ->
        Box(Modifier.fillMaxSize().graphicsLayer {
            val distance = abs(pager.getOffsetDistanceInPages(index)).coerceAtMost(1f)
            alpha = 1f - distance * .28f
            scaleX = 1f - distance * .025f
            scaleY = scaleX
        }.padding(horizontal = margin)) {
            when (Page.entries[index]) {
                Page.TEXT -> ChatPage(tools, wide, openTarget, network)
                Page.CAPTIONS -> GameVoicePage(tools, wide, network, openTarget)
                Page.QUEST -> MonitorPage(tools, wide, openTarget, network)
                Page.TRACKING -> TrackingPage(activity, wide)
                Page.SETTINGS -> SettingsPage(tools, wide, openTarget, openWeb, protectScreen)
            }
        }
    }
}
