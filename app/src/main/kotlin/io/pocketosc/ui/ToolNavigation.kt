package io.pocketosc.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pocketosc.MainActivity
import io.pocketosc.Page
import io.pocketosc.PocketSession
import io.pocketosc.TrackingState
import io.pocketosc.ui.captions.GameVoicePage
import io.pocketosc.ui.chat.ChatPage
import io.pocketosc.ui.quest.MonitorPage
import io.pocketosc.ui.settings.SettingsPage
import io.pocketosc.ui.tracking.TrackingPage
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
internal fun ToolNavigation(tools: PocketSession, rail: Boolean, modifier: Modifier = Modifier) {
    val ui = tools.ui
    val colors = MaterialTheme.colorScheme
    val quest = LocalQuestWindow.current
    val focus = LocalFocusManager.current
    val choose: (Page) -> Unit = { next ->
        if (next != ui.page) {
            focus.clearFocus(force = true)
            ui.page = next
        }
    }
    if (rail) {
        Surface(modifier.padding(start = 8.dp).width(82.dp), shape = RoundedCornerShape(38.dp),
            shadowElevation = 2.dp, color = colors.surface) {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState()).padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Page.entries.forEach { page -> NavItem(tools, page, Modifier.fillMaxWidth(), choose) }
            }
        }
    } else BoxWithConstraints(modifier.padding(start = 12.dp, end = 12.dp, bottom = 9.dp)
        .widthIn(max = 560.dp).fillMaxWidth()) {
        val nativeBar = !quest && !LocalReduced.current && LocalDensity.current.fontScale <= 1.22f &&
            (maxWidth >= 326.dp || LocalLanguage.current == "zh")
        if (Build.VERSION.SDK_INT >= 31 && nativeBar) {
            GlassKit.Navigation(ui.page, choose, Modifier.fillMaxWidth())
        } else Surface(Modifier.fillMaxWidth(), shape = CircleShape, color = colors.surface, shadowElevation = 4.dp) {
            Row(Modifier.selectableGroup().padding(5.dp)) {
                Page.entries.forEach { page -> NavItem(tools, page, Modifier.weight(1f), choose) }
            }
        }
    }
}

@Composable
private fun NavItem(tools: PocketSession, page: Page, modifier: Modifier, choose: (Page) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val hovered by source.collectIsHoveredAsState()
    val selected = tools.ui.page == page
    val fill by animateColorAsState(when {
        selected -> colors.primaryContainer
        hovered -> colors.surfaceVariant
        else -> Color.Transparent
    })
    val tint by animateColorAsState(if (selected) colors.primary else colors.onSurfaceVariant)
    val shape = RoundedCornerShape(28.dp)
    Column(modifier.clip(shape).background(fill)
        .then(if (focused) Modifier.border(2.dp, colors.primary, shape) else Modifier)
        .selectable(selected, source, null, role = Role.Tab, onClick = { choose(page) }).hoverable(source)
        .heightIn(min = if (LocalQuestWindow.current) 66.dp else 56.dp).padding(vertical = 4.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Symbol(page.glyph, tint = tint, size = 23.dp)
        Text(stringResource(page.label), color = tint, fontSize = 11.sp, lineHeight = 16.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ToolPages(activity: MainActivity, pager: PagerState, wide: Boolean, openTarget: () -> Unit,
                      openWeb: () -> Unit, protectScreen: () -> Unit, network: NetworkAccess) {
    val tools = activity.tools
    HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), pageSpacing = 16.dp,
        userScrollEnabled = !LocalQuestWindow.current,
        beyondViewportPageCount = if (activity.ui.cameraOpen) Page.entries.lastIndex else 0) { index ->
        Box(Modifier.fillMaxSize().graphicsLayer {
            val distance = abs(pager.getOffsetDistanceInPages(index)).coerceAtMost(1f)
            alpha = 1f - distance * .28f
            scaleX = 1f - distance * .025f
            scaleY = scaleX
        }) {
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
