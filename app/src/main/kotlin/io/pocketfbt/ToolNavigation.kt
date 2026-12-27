package io.pocketfbt

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlinx.coroutines.flow.drop

/** External page requests (toolbar, edit shortcut, controller) and swipes use one scroll position. */
@Composable
internal fun rememberToolPager(ui: TrackingState): PagerState {
    val pager = rememberPagerState(initialPage = ui.page.ordinal) { Page.entries.size }
    val focus = LocalFocusManager.current
    val destination = ui.page.ordinal
    // Only a user swipe can feed a settled position back. Intermediate pages from
    // a cancelled animateScrollToPage must never replace a newer tab selection.
    var navigating by remember { mutableStateOf(false) }
    LaunchedEffect(destination) {
        if (pager.currentPage != destination || pager.currentPageOffsetFraction != 0f) {
            focus.clearFocus(force = true)
            navigating = true
            try {
                pager.animateScrollToPage(destination, animationSpec = tween(280, easing = FastOutSlowInEasing))
            } finally {
                navigating = false
            }
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { if (navigating || pager.isScrollInProgress) null else pager.settledPage }
            .drop(1).collect { index ->
                if (index != null && ui.page.ordinal != index) {
                    focus.clearFocus(force = true)
                    ui.page = Page.entries[index]
                }
            }
    }
    return pager
}

@Composable
internal fun Tabs(tools: PocketSession, pager: PagerState) {
    val ui = tools.ui
    val quest = LocalQuestWindow.current
    val colors = MaterialTheme.colorScheme
    val label: @Composable (Page, Boolean) -> Unit = { page, selected ->
        val live = when (page) {
            Page.QUEST -> tools.monitor.running
            Page.TEXT -> tools.chat.publishing || tools.chat.live || tools.micProbe.running || tools.voice != null
            Page.TRACKING -> ui.cameraOpen
            Page.SETTINGS -> false
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(page.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.primary else colors.onSurfaceVariant,
                fontSize = (if (quest) 15 else 13).sp, letterSpacing = 0.sp)
            if (live) Spacer(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                .size(5.dp).background(colors.primary, RoundedCornerShape(50)))
        }
    }
    val choose: (Page) -> Unit = { ui.page = it }
    val selected = ui.page
    val pages = Page.entries
    val shape = RoundedCornerShape(13.dp)
    var drag by remember { mutableStateOf<Float?>(null) }
    // Only a drag on the tab strip overrides the pager. During a content swipe,
    // read its fractional position in the draw phase, including the return fling.
    var dropping by remember { mutableStateOf(false) }
    val swiping by pager.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dropping, selected, swiping) {
        if (dropping) {
            if (!swiping) animate(drag ?: selected.ordinal.toFloat(), selected.ordinal.toFloat(),
                animationSpec = tween(280, easing = FastOutSlowInEasing)) { value, _ -> drag = value }
            drag = null
            dropping = false
        }
    }
    val dragTabs = if (quest) Modifier else Modifier.pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragStart = { dropping = false },
                onDragCancel = { dropping = true },
                onDragEnd = {
                    drag?.let { choose(pages[it.roundToInt()]) }
                    dropping = true
                }
            ) { change, _ ->
                drag = (change.position.x * pages.size / size.width - .5f).coerceIn(0f, pages.lastIndex.toFloat())
            }
        }
    Box(Modifier.fillMaxWidth().height(if (quest) 58.dp else 54.dp).clip(RoundedCornerShape(16.dp))
        .background(colors.surfaceVariant.copy(alpha = .72f)).padding(3.dp).then(dragTabs)) {
        Spacer(Modifier.fillMaxHeight().fillMaxWidth(1f / pages.size)
            .graphicsLayer {
                val position = drag ?: (pager.currentPage + pager.currentPageOffsetFraction)
                translationX = size.width * position
            }.background(colors.surface, shape))
        Row(Modifier.fillMaxSize().selectableGroup()) {
            for (page in pages) {
                val source = remember { MutableInteractionSource() }
                val focused by source.collectIsFocusedAsState()
                val hovered by source.collectIsHoveredAsState()
                val highlight = when {
                    quest && focused -> Modifier.border(2.dp, colors.primary, shape)
                    quest && hovered -> Modifier.background(colors.primary.copy(alpha = .14f), shape)
                    else -> Modifier
                }
                Box(Modifier.weight(1f).clip(shape).then(highlight).selectable(
                    selected == page, interactionSource = source, indication = null, role = Role.Tab,
                    onClick = { choose(page) }
                )) { label(page, selected == page) }
            }
        }
    }
}

/** Retain the single PreviewView even on the farthest page while a camera session is running. */
@Composable
internal fun ToolPages(activity: MainActivity, pager: PagerState, wide: Boolean, openTarget: () -> Unit,
                      openWeb: () -> Unit, protectScreen: () -> Unit, network: NetworkAccess,
                      modifier: Modifier = Modifier) {
    HorizontalPager(state = pager, modifier = modifier.fillMaxWidth(), pageSpacing = 12.dp,
        userScrollEnabled = !LocalQuestWindow.current,
        beyondViewportPageCount = if (activity.ui.cameraOpen) Page.entries.lastIndex else 1) { index ->
        Box(Modifier.fillMaxSize().graphicsLayer {
            val distance = abs(pager.getOffsetDistanceInPages(index)).coerceAtMost(1f)
            alpha = 1f - distance * .22f
            scaleX = 1f - distance * .025f
            scaleY = scaleX
        }) {
            when (Page.entries[index]) {
                Page.QUEST -> MonitorPage(activity.tools, wide, openTarget, network)
                Page.TEXT -> ChatPage(activity.tools, wide, openTarget, network)
                Page.TRACKING -> Box(Modifier.fillMaxSize().padding(top = LocalToolHeaderInset.current)) {
                    TrackingPage(activity, wide)
                }
                Page.SETTINGS -> SettingsPage(activity.tools, openTarget, openWeb, protectScreen)
            }
        }
    }
}
