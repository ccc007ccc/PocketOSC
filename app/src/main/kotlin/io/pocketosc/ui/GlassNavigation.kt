package io.pocketosc.ui

import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.NativeControlLensStyle
import io.github.neoruaa.glasmio.glass.nativeControlLens
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCombinedBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.glass.render.drawPlainBackdrop
import io.pocketosc.Page
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Glasmio's tab lens with a continuous page coordinate. The plate, accessible
 * buttons and selected artwork are siblings. No layer records its own consumer.
 */
@RequiresApi(33)
@Composable
internal fun GlassNavigation(
    modifier: Modifier,
    motion: ToolPager,
    rail: Boolean,
    tabs: @Composable (Modifier, State<Float>?) -> Unit,
) {
    val plate = rememberLayerBackdrop()
    val artwork = rememberLayerBackdrop()
    val source = rememberCombinedBackdrop(LocalGlassBackdrop.current, plate)
    val dark = LocalNight.current
    var pressed by remember { mutableStateOf(false) }
    val density = LocalDensity.current.density
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    var slotPx by remember(rail) { mutableFloatStateOf(0f) }
    val flex = remember(rail) { mutableStateOf(TabFlex.Frame()) }
    val puff = animateFloatAsState(if (pressed) 1f else 0f,
        spring(dampingRatio = .62f, stiffness = if (pressed) 410f else 305f), label = "Bar press")
    val lift = animateFloatAsState(
        // A page swipe moves the resting selector. Only direct bar contact lifts it.
        if (pressed) 1f else 0f,
        spring(dampingRatio = .75f, stiffness = 620f, visibilityThreshold = .002f),
        label = "Glass lift",
    )
    LaunchedEffect(motion, slotPx, density) {
        flex.value = TabFlex.Frame()
        if (slotPx <= 0f) return@LaunchedEffect
        val slot = slotPx / density
        val dynamics = TabFlex(motion.position * slot)
        val duration = coroutineContext[MotionDurationScale]
        // The pager always positions the lens. Only a gesture on the bar feeds the
        // flex springs. A subsequent swipe must not inherit the previous drag.
        var center = motion.position * slot
        var touching = false
        snapshotFlow { if (pressed) motion.position else null }.collect { position ->
            if (position == null) {
                touching = false
                return@collect
            }
            if (!touching) {
                center = position * slot
                dynamics.reset(center)
                touching = true
            }
            var previous = 0L
            do {
                val frame = withFrameNanos { time ->
                    val dt = if (previous == 0L) 1f / 60f else (time - previous) / 1e9f
                    previous = time
                    val scale = duration?.scaleFactor ?: 1f
                    if (pressed) center = motion.position * slot
                    if (scale <= 0f) {
                        dynamics.reset(center)
                        null
                    } else dynamics.step(center, slot + 16f * lift.value, pressed, dt / scale)
                }
                flex.value = frame ?: TabFlex.Frame()
            } while (frame != null)
        }
    }
    Box(modifier.pointerInput(motion, rail, direction) {
        // Observe the first contact without stealing clicks or the horizontal drag.
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val inset = NavInset.toPx()
                val axis = if (rail) size.height else size.width
                val contact = if (rail) down.position.y else if (direction < 0f) size.width - down.position.x else down.position.x
                val slot = (axis - 2f * inset).coerceAtLeast(1f) / Page.entries.size
                // A tap on a different tab must not lift the old one under empty space.
                pressed = abs((contact - inset) / slot - .5f - motion.position) <= .5f
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (!rail && !pressed) {
                        val touch = event.changes.firstOrNull { it.id == down.id }
                        if (touch != null && abs(touch.position.x - down.position.x) > viewConfiguration.touchSlop) pressed = true
                    }
                } while (event.changes.any { it.pressed })
                pressed = false
            }
        } finally {
            pressed = false
        }
    }.graphicsLayer {
        // Keep the external hit area stationary while the platter swells.
        val travel = (14.dp.toPx() / size.maxDimension.coerceAtLeast(1f)).coerceAtMost(.045f)
        scaleX = 1f + travel * puff.value
        scaleY = scaleX
    }) {
        GlassSurface(Modifier.matchParentSize(), shape = CircleShape, exportedBackdrop = plate) {}
        tabs(Modifier, null)
        // The lens samples accent-coloured, magnified artwork. It owns no input
        // or accessibility nodes and is only drawn into its private recording.
        val recording = remember(artwork) {
            Modifier.clearAndSetSemantics {}.layerBackdrop(artwork).drawWithContent {
                if (drawContext.graphicsLayer === artwork.graphicsLayer) drawContent()
            }
        }
        tabs(Modifier.matchParentSize().then(recording), lift)
        val lens = remember(source, artwork, dark, lift, rail, direction, flex, density) {
            Modifier.drawPlainBackdrop(source, shape = { CircleShape }, effects = {
                nativeControlLens(
                    style = NativeControlLensStyle.TabBarIndicator, liftProgress = lift.value.coerceAtLeast(0f),
                    isDark = dark, liftedContent = artwork,
                )
            }, layerBlock = {
                val deformation = flex.value
                scaleX = if (rail) deformation.across else deformation.along
                scaleY = if (rail) deformation.along else deformation.across
                if (rail) translationY = deformation.drift * density
                else translationX = deformation.drift * density * direction
            })
        }
        Box(Modifier.matchParentSize().padding(NavInset).onSizeChanged {
            slotPx = (if (rail) it.height else it.width).toFloat() / Page.entries.size
        }) {
            Box(Modifier.fillMaxSize().layout { measurable, constraints ->
                val width = constraints.maxWidth
                val height = constraints.maxHeight
                val slot = (if (rail) height else width).toFloat() / Page.entries.size
                val expansion = 16.dp.toPx() * lift.value.coerceAtLeast(0f)
                val w = ((if (rail) width.toFloat() else slot) + expansion).roundToInt().coerceAtLeast(1)
                val h = ((if (rail) slot else height.toFloat()) + expansion).roundToInt().coerceAtLeast(1)
                val child = measurable.measure(Constraints.fixed(w, h))
                layout(width, height) {
                    val center = (motion.position + .5f) * slot
                    val x = if (rail) (width - w) / 2 else (center - w / 2f).roundToInt()
                    val y = if (rail) (center - h / 2f).roundToInt() else (height - h) / 2
                    child.placeRelative(x, y)
                }
            }.then(lens))
        }
    }
}
