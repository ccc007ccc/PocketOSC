package io.pocketosc.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.pocketosc.R
import io.pocketosc.chat.ChatSession
import io.pocketosc.chat.splitCycleRange
import io.pocketosc.chat.splitIntervals
import io.pocketosc.ui.*

@Composable
internal fun SplitSummary(chat: ChatSession, compact: Boolean, settings: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val playing = chat.interruptible
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 2.dp)
        .clip(shape).background(if (playing) colors.primaryContainer else colors.surfaceContainerLow)
        .clickable(enabled = !chat.locked || playing, role = Role.Button,
            onClickLabel = stringResource(if (playing) R.string.chat_split_stop else R.string.chat_split_settings)) {
            if (playing) chat.cancelPages() else settings()
        }.heightIn(min = if (compact) 34.dp else 40.dp).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Symbol(Glyph.Clock, size = 16.dp, tint = colors.primary)
        Text(if (playing) notice(chat.output) else stringResource(R.string.chat_split_hint, chat.splitSeconds, chat.splitCycles),
            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = if (playing) colors.onPrimaryContainer else colors.onSurfaceVariant,
            maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
        if (playing) Text(stringResource(R.string.chat_split_stop),
            style = MaterialTheme.typography.labelMedium, color = colors.primary, fontWeight = FontWeight.Bold)
        else Symbol(Glyph.Chevron, size = 14.dp, tint = colors.outline)
    }
}

@Composable
internal fun SplitSettings(chat: ChatSession, close: () -> Unit) {
    PocketSheet(stringResource(R.string.chat_split_settings), close) {
        Group {
            ToggleRow(stringResource(R.string.chat_split), chat.split, enabled = !chat.locked,
                subtitle = stringResource(R.string.chat_split_detail), onChange = chat::enableSplit)
        }
        Panel {
            val seconds = chat.splitSeconds
            val cycles = chat.splitCycles
            Text(stringResource(R.string.chat_split_seconds), style = MaterialTheme.typography.titleMedium)
            Segments(splitIntervals.map { stringResource(R.string.chat_split_duration, it) },
                splitIntervals.indexOf(seconds), enabled = chat.split && !chat.locked) {
                chat.configureSplit(splitIntervals[it], cycles)
            }
            Text(stringResource(R.string.chat_split_cycles), style = MaterialTheme.typography.titleMedium)
            Segments(splitCycleRange.map { it.toString() }, splitCycleRange.indexOf(cycles),
                enabled = chat.split && !chat.locked) {
                chat.configureSplit(seconds, splitCycleRange.first + it)
            }
            Note(stringResource(R.string.chat_split_cycle, seconds, cycles))
        }
        Note(stringResource(R.string.chat_split_live))
    }
}
