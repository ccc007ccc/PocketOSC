package io.pocketfbt

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import io.pocketfbt.translation.PreviewSample
import io.pocketfbt.translation.TranslationOptions
import io.pocketfbt.translation.TranslationPage
import io.pocketfbt.translation.pageDurationMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val languages = mapOf("en" to "英语", "ja" to "日语", "ko" to "韩语")

/** Only display choices persist. Sample playback has no destination, microphone or network access. */
@Composable
internal fun TranslationPreview(tools: PocketSession, wide: Boolean, check: () -> Unit, back: () -> Unit,
                                modes: @Composable RowScope.() -> Unit) {
    BackHandler(enabled = tools.ui.page == Page.TEXT, onBack = back)
    val prefs = LocalContext.current.getSharedPreferences(tools.name, Context.MODE_PRIVATE)
    var options by remember(prefs) {
        val selected = prefs.getString("translationTargets", null).orEmpty().split(',')
            .filter { it in languages }.distinct().ifEmpty { listOf("en") }
        mutableStateOf(TranslationOptions(selected, prefs.getBoolean("translationOriginal", false),
            prefs.getBoolean("translationLabels", false)))
    }
    fun update(next: TranslationOptions) {
        options = next
        prefs.edit {
            putString("translationTargets", next.targets.joinToString(","))
            putBoolean("translationOriginal", next.showOriginal)
            putBoolean("translationLabels", next.labels)
        }
    }
    var sample by rememberSaveable { mutableStateOf(PreviewSample.SHORT) }
    val settings: @Composable () -> Unit = {
        Panel {
            Text("离线翻译 · 固定样例", style = MaterialTheme.typography.titleMedium)
            Note("模拟游戏开关麦和手机收音。不录音、不联网、不发送 OSC。实际识别和翻译模型尚未接入。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (item in PreviewSample.entries) {
                    FilterChip(sample == item, { sample = item }, { Text(item.title) })
                }
            }
            Text("中文 → " + options.targets.joinToString("、") { languages.getValue(it) })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val selected = options.targets
                for ((language, label) in languages) {
                    val active = language in selected
                    FilterChip(active, {
                        update(options.copy(targets = if (active) selected - language else selected + language))
                    }, { Text(label) }, enabled = !active || selected.size > 1)
                }
            }
            if (options.targets.size > 1) {
                Note("第一项是主译文。点下方语言将它移到最前。")
                FlowRow {
                    for (code in options.targets.drop(1)) {
                        TextButton({ update(options.copy(targets = listOf(code) + (options.targets - code))) }) {
                            Text("置顶" + languages.getValue(code))
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(options.showOriginal, { update(options.copy(showOriginal = !options.showOriginal)) }, { Text("显示原文") })
                FilterChip(options.labels, { update(options.copy(labels = !options.labels)) }, { Text("语种标签") })
            }
        }
    }
    val preview: @Composable () -> Unit = {
        key(sample, options) { SamplePages(sample, options, tools.ui.page == Page.TEXT) }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            modes()
            TextButton(check) { Text("检查开麦") }
        }
        val gap = Arrangement.spacedBy(10.dp)
        val scroll = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 14.dp)
        if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = gap) {
            Column(Modifier.weight(1f).then(scroll)) { settings() }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 14.dp)) { preview() }
        } else Column(Modifier.fillMaxSize().then(scroll), verticalArrangement = gap) {
            preview()
            settings()
        }
    }
}

@Composable
private fun SamplePages(sample: PreviewSample, options: TranslationOptions, visible: Boolean) {
    var pages by remember { mutableStateOf<List<TranslationPage>?>(null) }
    var index by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        pages = try {
            withContext(Dispatchers.Default) { sample.pages(options) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
    }
    Panel {
        Text("聊天框预览", style = MaterialTheme.typography.titleMedium)
        val ready = pages
        if (ready.isNullOrEmpty()) {
            Note(if (ready == null) "正在排版…" else "无法排版此样例。", error = ready != null)
            return@Panel
        }
        val text = ready[index].text
        Text(text)
        Note("${text.length} / $CHAT_LIMIT 单元 · ${chatLines(text)} / $LINE_LIMIT 行 · 第 ${index + 1}/${ready.size} 页")
        if (ready.size > 1) {
            LaunchedEffect(playing, visible) {
                if (!visible) playing = false
                while (playing && index < ready.lastIndex) {
                    delay(pageDurationMs(ready[index].text))
                    index++
                }
                playing = false
            }
            FlowRow {
                TextButton({ index-- }, enabled = !playing && index > 0) { Text("上一页") }
                TextButton({ index++ }, enabled = !playing && index < ready.lastIndex) { Text("下一页") }
                TextButton({
                    if (!playing) index = 0
                    playing = !playing
                }) { Text(if (playing) "停止演示" else "自动翻页") }
            }
        }
    }
}
