package io.pocketosc.ui.models

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.pocketosc.MainActivity
import io.pocketosc.R
import io.pocketosc.components.ComponentLibrary
import io.pocketosc.ui.*

/** Only list content moves. Each category owns its scroll state even while off screen. */
@Composable
internal fun ModelCenter(activity: MainActivity, initial: ModelSection, close: () -> Unit) {
    var section by rememberSaveable(initial) { mutableStateOf(initial) }
    val saved = rememberSaveableStateHolder()
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val lists = ModelSection.entries.map { key(it) { rememberLazyListState() } }
    val library = activity.tools.components
    val request = rememberModelAction(activity)
    PocketModal(close, ModalSize.LIBRARY) { dismiss ->
        // Compose expands small touch targets and computes accessibility bounds
        // in draw order. Scrolled rows must never occlude the category controls.
        val shallow = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 280.dp }
        val title = stringResource(R.string.models_center)
        Column(Modifier.fillMaxWidth().zIndex(1f).semantics { paneTitle = title }) {
            if (shallow) {
                // A letterboxed window has room for just one fixed row. Storage
                // usage and transfer controls scroll with the list in this case.
                Row(Modifier.fillMaxWidth().padding(start = 13.dp, end = 10.dp, top = 5.dp, bottom = 1.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    LibraryTabs(section, Modifier.weight(1f)) { section = it }
                    CloseLibrary(dismiss)
                }
            } else {
                LibraryHeader(library, dismiss)
                LibraryTabs(section, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)) { section = it }
                LibraryTransfers(library)
            }
        }
        // Commit taps synchronously. A finishing vertical fling must never cancel a category change.
        val swipe = Modifier.pointerInput(direction) {
            var distance = 0f
            detectHorizontalDragGestures(
                onDragStart = { distance = 0f },
                onHorizontalDrag = { change, delta -> distance += delta; change.consume() },
                onDragEnd = {
                    val threshold = minOf(size.width * .20f, 64.dp.toPx())
                    val step = when {
                        distance * direction < -threshold -> 1
                        distance * direction > threshold -> -1
                        else -> 0
                    }
                    ModelSection.entries.getOrNull(section.ordinal + step)?.let { section = it }
                }
            )
        }
        AnimatedContent(section, Modifier.fillMaxWidth().weight(1f).clipToBounds().then(swipe),
            transitionSpec = {
                val sign = (if (targetState.ordinal > initialState.ordinal) 1 else -1) * direction
                (fadeIn(tween(200, 40)) + slideInHorizontally(tween(255)) { sign * it / 5 }) togetherWith
                    (fadeOut(tween(140)) + slideOutHorizontally(tween(215)) { -sign * it / 6 })
            }, label = "Library category") { current ->
            saved.SaveableStateProvider(current.name) {
                ModelList(activity, current, lists[current.ordinal], request, dismiss,
                    summary = if (shallow) ({
                        Box(Modifier.padding(horizontal = 6.dp)) { StorageUsage(library) }
                        LibraryTransfers(library)
                    }) else null)
            }
        }
    }
}

@Composable
private fun LibraryHeader(library: ComponentLibrary, dismiss: () -> Unit) {
    val compact = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 440.dp }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp,
        top = if (compact) 3.dp else 7.dp, bottom = if (compact) 1.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        GlyphTile(Glyph.Models)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.models_center), Modifier.semantics { heading() },
                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            StorageUsage(library)
        }
        CloseLibrary(dismiss)
    }
}

@Composable
private fun StorageUsage(library: ComponentLibrary) {
    val usage = stringResource(R.string.models_usage, storageSize(library.disk))
    Text(if (library.checking) "$usage · " + stringResource(R.string.status_checking) else usage,
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun CloseLibrary(dismiss: () -> Unit) {
    RoundButton(Glyph.Close, stringResource(R.string.action_close),
        Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = .72f), CircleShape), onClick = dismiss)
}

@Composable
private fun LibraryTabs(section: ModelSection, modifier: Modifier, select: (ModelSection) -> Unit) {
    val position by animateFloatAsState(section.ordinal.toFloat(), tween(255), label = "Library selection")
    val labels = listOf(stringResource(R.string.models_speech), stringResource(R.string.models_body),
        stringResource(R.string.models_runtimes))
    val colors = MaterialTheme.colorScheme
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val dark = LocalNight.current
    val scale = LocalDensity.current.fontScale
    Box(modifier
        .background(colors.onSurface.copy(alpha = if (dark) .12f else .075f), CircleShape).padding(3.dp)) {
        Box(Modifier.matchParentSize()) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(1f / labels.size)
                .graphicsLayer {
                    translationX = direction * size.width * position
                }.shadow(2.dp, CircleShape)
                .background(if (dark) colors.surfaceBright else colors.surface, CircleShape)
                .border(.7.dp, Color.White.copy(alpha = if (dark) .22f else .85f), CircleShape))
        }
        Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            labels.forEachIndexed { index, label ->
                val selected = index == section.ordinal
                val tint by animateColorAsState(if (selected) colors.onSurface else colors.onSurfaceVariant,
                    tween(160), label = "Library tab")
                Box(Modifier.weight(1f).clip(CircleShape)
                    .selectable(selected, role = Role.Tab) {
                        select(ModelSection.entries[index])
                    }.heightIn(min = if (LocalQuestWindow.current) 50.dp else 41.dp)
                    .padding(horizontal = 3.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                    Text(label, color = tint, style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = if (scale > 1.12f) 2 else 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun LibraryTransfers(library: ComponentLibrary) {
    val progress = library.downloadProgress() ?: return
    Row(Modifier.fillMaxWidth().padding(horizontal = 17.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LinearProgressIndicator({ progress.percent / 100f }, Modifier.weight(1f))
        Text("${progress.percent}%", style = MaterialTheme.typography.labelMedium)
        CompactAction(stringResource(R.string.models_pause_all)) { library.pauseAll() }
    }
    if (library.backgroundLimited) Box(Modifier.padding(horizontal = 18.dp)) {
        Note(stringResource(R.string.models_background), error = true)
    }
}
