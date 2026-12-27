package io.pocketosc.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.DragScope
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalFocusManager
import io.pocketosc.Page
import io.pocketosc.TrackingState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.drop

/** Visual state must follow the pager even when a swipe is cancelled. The session's
 * page only changes on a deliberate selection or a settled swipe, never in transit. */
@Stable
internal class ToolPager(val state: PagerState) {
    val position: Float get() = (state.currentPage + state.currentPageOffsetFraction)
        .coerceIn(0f, Page.entries.lastIndex.toFloat())

    private var jump by mutableStateOf<DirectJump?>(null)
    var navigating by mutableStateOf(false)
        private set

    fun titleOffset(index: Int): Float = jump?.offset(index, position) ?: (index - position).coerceIn(-1f, 1f)
    fun emphasis(index: Int): Float = (1f - abs(titleOffset(index))).coerceIn(0f, 1f)

    suspend fun select(destination: Int) {
        if (position == destination.toFloat() && !state.isScrollInProgress) return
        navigating = true
        val start = position
        try {
            if (abs(start.roundToInt() - destination) <= 1) {
                state.animateScrollToPage(destination, animationSpec = tween(280, easing = FastOutSlowInEasing))
            } else {
                // PagerState.animateScrollToPage can pre-jump over several pages.
                // Scroll in page units so the indicator also travels the full distance.
                jump = DirectJump(start, destination)
                state.scroll {
                    with(state) { updateTargetPage(destination) }
                    animate(start, destination.toFloat(), animationSpec = tween(280, easing = FastOutSlowInEasing)) { at, _ ->
                        val layout = state.layoutInfo
                        scrollBy((at - position) * (layout.pageSize + layout.pageSpacing))
                    }
                }
            }
        } finally {
            jump = null
            navigating = false
        }
    }
}

/**
 * Let the navigation strip scrub the same pager that handles a swipe on the page.
 * Hold the scroll mutation until snapping completes so preview pages never commit
 * changes to a recording, draft, or the session's active page.
 */
internal class TabDrag(private val motion: ToolPager, rtl: Boolean) : DraggableState {
    private val direction = if (rtl) -1f else 1f
    var width = 0
    private var cursor = 0f
    private val slot get() = width.coerceAtLeast(1).toFloat() / Page.entries.size
    private val stride get() = motion.state.layoutInfo.run { pageSize + pageSpacing }

    fun start(x: Float) {
        cursor = (if (direction < 0) width - x else x) / slot - .5f
    }

    override suspend fun drag(dragPriority: MutatePriority, block: suspend DragScope.() -> Unit) {
        motion.state.scroll(dragPriority) {
            val gesture = object : DragScope {
                override fun dragBy(pixels: Float) {
                    cursor += direction * pixels / slot
                    val target = cursor.coerceIn(0f, Page.entries.lastIndex.toFloat())
                    scrollBy((target - motion.position) * stride)
                }
            }
            gesture.block()
            val at = motion.position
            val target = at.roundToInt()
            with(motion.state) { updateTargetPage(target) }
            animate(at, target.toFloat(), animationSpec = tween(145)) { value, _ ->
                scrollBy((value - motion.position) * stride)
            }
        }
    }

    override fun dispatchRawDelta(delta: Float) {
        motion.state.dispatchRawDelta(direction * delta / slot * stride)
    }
}

/** A tap from Chat to Settings should never flash three unrelated headings. */
internal class DirectJump(private val start: Float, private val end: Int) {
    private val origin = start.roundToInt()
    private val direction = if (start < end) 1f else -1f
    fun offset(index: Int, position: Float): Float {
        val progress = ((position - start) / (end - start)).coerceIn(0f, 1f)
        return when (index) {
            origin -> -direction * progress
            end -> direction * (1f - progress)
            else -> 1f
        }
    }
}

@Composable
internal fun rememberToolPager(ui: TrackingState): ToolPager {
    val pager = rememberPagerState(initialPage = ui.page.ordinal) { Page.entries.size }
    val motion = remember(pager) { ToolPager(pager) }
    val focus = LocalFocusManager.current
    val destination = ui.page.ordinal
    var request by remember { mutableIntStateOf(destination) }
    LaunchedEffect(destination) {
        request = destination
        if (motion.position != destination.toFloat()) {
            focus.clearFocus(force = true)
            motion.select(destination)
        }
    }
    LaunchedEffect(motion) {
        snapshotFlow { if (motion.navigating || pager.isScrollInProgress) null else pager.settledPage }
            .drop(1).collect { index ->
                // Do not let a cancelled jump overwrite the next command before it starts.
                if (index != null && ui.page.ordinal == request && request != index) {
                    focus.clearFocus(force = true)
                    ui.page = Page.entries[index]
                }
            }
    }
    return motion
}
