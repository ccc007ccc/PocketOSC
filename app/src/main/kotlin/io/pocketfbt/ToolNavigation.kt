package io.pocketfbt

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import androidx.compose.ui.draw.shadow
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
    LaunchedEffect(destination) {
        if (pager.currentPage != destination || pager.currentPageOffsetFraction != 0f) {
            focus.clearFocus(force = true)
            pager.animateScrollToPage(destination, animationSpec = tween(320, easing = FastOutSlowInEasing))
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect { index ->
            if (ui.page.ordinal != index) {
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
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(13.dp)
    val pages = Page.entries
    Box(Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(16.dp)).padding(3.dp)) {
        Box(Modifier.matchParentSize()) {
            Spacer(Modifier.fillMaxHeight().fillMaxWidth(1f / pages.size)
                .graphicsLayer { translationX = size.width * (pager.currentPage + pager.currentPageOffsetFraction) }
                .shadow(2.dp, shape, ambientColor = colors.primary, spotColor = colors.primary)
                .background(colors.surface, shape))
        }
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            for (page in pages) {
                val selected = page.ordinal == pager.currentPage
                val ink by animateColorAsState(if (selected) colors.primary else colors.onSurfaceVariant,
                    tween(180), label = "tab text")
                val live = when (page) {
                    Page.QUEST -> tools.monitor.running
                    Page.TEXT -> tools.chat.publishing
                    Page.TRACKING -> ui.cameraOpen
                }
                Row(Modifier.weight(1f).clip(shape).selectable(selected, role = Role.Tab) {
                    ui.page = page
                }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center) {
                    AnimatedVisibility(live, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                        Spacer(Modifier.padding(end = 6.dp).size(7.dp).background(colors.primary, RoundedCornerShape(4.dp)))
                    }
                    Text(page.title, maxLines = 1, fontWeight = FontWeight.SemiBold, color = ink, fontSize = 14.sp)
                }
            }
        }
    }
}

/** Retain the single PreviewView even on the farthest page while a camera session is running. */
@Composable
internal fun ToolPages(activity: MainActivity, pager: PagerState, wide: Boolean, openTarget: () -> Unit,
                      network: NetworkAction, modifier: Modifier = Modifier) {
    HorizontalPager(state = pager, modifier = modifier.fillMaxWidth(), pageSpacing = 12.dp,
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
                Page.TRACKING -> TrackingPage(activity, wide)
            }
        }
    }
}
