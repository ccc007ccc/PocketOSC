package io.pocketosc.ui.chat

import android.content.ClipData
import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.pocketosc.R
import io.pocketosc.chat.SentMessage
import io.pocketosc.ui.GlassKit
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.LocalGlass
import io.pocketosc.ui.LocalNight
import io.pocketosc.ui.Symbol
import kotlinx.coroutines.launch

@Composable
internal fun ChatTimeline(history: List<SentMessage>, configured: Boolean, modifier: Modifier,
                          openTarget: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val initialMessage = remember { history.lastOrNull()?.id ?: 0L }
    val position = rememberLazyListState()
    val copy = stringResource(R.string.action_copy)
    val label = stringResource(R.string.nav_chat)
    LaunchedEffect(history.lastOrNull()?.id) {
        if (history.isNotEmpty()) position.scrollToItem(0)
    }
    if (history.isEmpty()) BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val art = maxHeight >= 218.dp
        val roomy = maxHeight >= 102.dp
        Column(Modifier.widthIn(max = 330.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (art) ChatMark()
            if (roomy || configured) Text(stringResource(R.string.chat_start), textAlign = TextAlign.Center,
                fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
            if (roomy) Text(stringResource(if (configured) R.string.chat_hint else R.string.chat_setup),
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp,
                lineHeight = 18.sp, textAlign = TextAlign.Center)
            if (!configured) Button(onClick = openTarget, modifier = Modifier.padding(top = 5.dp)) {
                Symbol(Glyph.Target, size = 17.dp)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.choose_target))
            }
        }
    } else LazyColumn(modifier, state = position, reverseLayout = true,
        contentPadding = PaddingValues(top = 10.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(history.asReversed(), key = { it.id }) { message ->
            val enter = remember(message.id) {
                Animatable(if (message.id > initialMessage && message == history.last()) 0f else 1f)
            }
            LaunchedEffect(message.id) { if (enter.value < 1f) enter.animateTo(1f, tween(300)) }
            Box(Modifier.fillMaxWidth().animateItem(fadeInSpec = null).graphicsLayer {
                alpha = enter.value
                translationY = (1f - enter.value) * 16.dp.toPx()
                transformOrigin = TransformOrigin(1f, 1f)
                scaleX = .94f + .06f * enter.value
                scaleY = scaleX
            }, contentAlignment = Alignment.CenterEnd) {
                val bubble = Modifier.padding(start = 36.dp).widthIn(max = 480.dp)
                    .clickable(onClickLabel = copy) {
                        scope.launch { clipboard.setClipEntry(ClipData.newPlainText(label, message.text).toClipEntry()) }
                    }
                if (Build.VERSION.SDK_INT >= 31 && LocalGlass.current) GlassKit.Bubble(message.text, bubble)
                else Box(bubble.clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)).background(Color(0xff007963))
                    .padding(horizontal = 15.dp, vertical = 10.dp)) {
                    Text(message.text, color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun ChatMark() {
    val dark = LocalNight.current
    Canvas(Modifier.size(124.dp, 95.dp).clearAndSetSemantics { }) {
        val unit = size.width / 124f
        fun p(x: Float, y: Float) = Offset(x * unit, y * unit)
        drawCircle(Brush.radialGradient(listOf(Color(0x3005bc90), Color.Transparent), p(62f, 53f), 52f * unit),
            radius = 52f * unit, center = p(62f, 53f))
        fun DrawScope.speech(left: Float, top: Float, w: Float, rear: Boolean, fill: Brush) {
            fun x(v: Float) = (left + w * if (rear) 1f - v else v) * unit
            fun y(v: Float) = (top + w * v) * unit
            val path = Path().apply {
                moveTo(x(.5f), y(0f))
                cubicTo(x(.78f), y(0f), x(1f), y(.17f), x(1f), y(.4f))
                cubicTo(x(1f), y(.66f), x(.72f), y(.86f), x(.43f), y(.8f))
                quadraticTo(x(.29f), y(.91f), x(.1f), y(.9f))
                quadraticTo(x(.19f), y(.82f), x(.195f), y(.72f))
                cubicTo(x(-.21f), y(.48f), x(.06f), y(0f), x(.5f), y(0f))
                close()
            }
            drawPath(path, fill)
        }
        speech(49f, 26f, 63f, true, Brush.linearGradient(listOf(
            if (dark) Color(0xff76eac8) else Color(0xffb7f4e4), Color(0xff4dd1af)), p(67f, 27f), p(101f, 84f)))
        speech(11f, 10f, 73f, false, Brush.linearGradient(listOf(Color(0xff08ab87), Color(0xff006755)),
            p(21f, 8f), p(66f, 68f)))
        val points = listOf(p(29f, 40f), p(37f, 40f), p(40f, 33f), p(45f, 47f),
            p(50f, 28f), p(55f, 40f), p(65f, 40f))
        points.zipWithNext().forEach { (a, b) -> drawLine(Color.White, a, b, 3.9f * unit, StrokeCap.Round) }
    }
}
