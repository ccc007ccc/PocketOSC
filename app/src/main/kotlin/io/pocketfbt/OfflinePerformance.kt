package io.pocketfbt

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.pocketfbt.translation.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fixed synthesized phrase, 16 kHz, mono, signed PCM16 LE, bundled as a raw resource. */
internal suspend fun loadOfflineBenchmarkAudio(context: Context): ShortArray = withContext(Dispatchers.IO) {
    val bytes = context.resources.openRawResource(R.raw.offline_benchmark_speech).use { it.readBytes() }
    check(bytes.size in 2..16 * 32_000 && bytes.size % 2 == 0)
    ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
}

@Composable
internal fun OfflinePerformanceDialog(tools: PocketSession, speech: Boolean = true, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val modes = if (speech) listOf(BenchmarkRequest.SPEECH_TRANSLATION, BenchmarkRequest.ASR, BenchmarkRequest.MT)
        else listOf(BenchmarkRequest.MT)
    var mode by remember(speech) { mutableStateOf(modes.first()) }
    var backend by remember(speech) { mutableStateOf(tools.speechBackend) }
    var job by remember { mutableStateOf<Job?>(null) }
    var running by remember { mutableStateOf(false) }
    var canceling by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<BenchmarkProgress?>(null) }
    var result by remember { mutableStateOf<BenchmarkResult?>(null) }
    var error by remember { mutableStateOf("") }
    val ready = (!mode.speech || tools.backendReady(backend)) &&
        (!mode.translation || tools.translationModelReady)
    val busy = tools.offlineBenchmarkBlocked
    fun cancel() {
        if (running) { canceling = true; job?.cancel() }
    }
    fun dismiss() { cancel(); close() }
    fun start() {
        if (running || !ready || busy) return
        running = true
        result = null
        error = ""
        progress = null
        job = scope.launch {
            try {
                result = tools.offline.benchmarkOfflineModels(mode, backend) { progress = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "测速未完成。请确认所需模型已校验，且其他语音或发送任务已结束。"
            } finally {
                running = false
                canceling = false
                progress = null
            }
        }
    }
    Dialog(::dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BlurDialogBackground()
        val colors = MaterialTheme.colorScheme
        Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(24.dp),
            color = colors.background, contentColor = colors.onSurface) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("离线模型性能", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = ::dismiss) { Text("返回") }
                }
                Panel {
                    Text("测试后端", style = MaterialTheme.typography.titleMedium)
                    if (mode.translation) Note("文字翻译 · CPU")
                    if (mode.speech) {
                        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (choice in SpeechBackend.entries.filter(tools::backendSupported)) {
                                CompactChoice(choice.title, backend == choice, enabled = !running) {
                                    backend = choice
                                    result = null
                                    error = ""
                                }
                            }
                        }
                    }
                    Note(if (mode.speech) "使用应用内置的合成英文样音。测试不开麦、不联网，也不向 VRChat 发消息。"
                        else "将固定英文样句翻译成中文。测试不开麦、不联网，也不向 VRChat 发消息。")
                    if (modes.size > 1) FlowRow(Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (choice in modes) CompactChoice(choice.label, mode == choice, enabled = !running) {
                            mode = choice
                            result = null
                            error = ""
                        }
                    }
                    when {
                        !ready -> Note("请先在离线模型中安装并校验所选测试需要的模型。")
                        busy && !running -> Note("请先结束其他测速、语音、追踪或发送任务，并关闭实时显示。")
                    }
                    if (running) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                            val step = progress
                            Note(when {
                                canceling -> "正在结束当前推理…"
                                step != null -> "第 ${step.round} / ${step.rounds} 轮 · ${step.step.label}"
                                else -> "正在准备固定样例…"
                            })
                        }
                        OutlinedButton(onClick = ::cancel, enabled = !canceling) { Text("取消测试") }
                    } else Button(onClick = ::start, enabled = ready && !busy) { Text("开始测试") }
                    if (error.isNotEmpty()) Note(error, error = true)
                }
                result?.let { OfflinePerformanceResult(it, backend) }
            }
        }
    }
}

private fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.2f 秒", ms / 1_000.0)

@Composable
private fun OfflinePerformanceResult(result: BenchmarkResult, backend: SpeechBackend) {
    Panel {
        Text("测试结果", style = MaterialTheme.typography.titleMedium)
        result.audioMs?.let { Note("样音时长 ${seconds(it)}") }
        val asr = result.recognition
        if (asr != null) {
            OfflineTiming("语音识别 · " + backend.title, asr)
            result.audioMs?.takeIf { it > 0 }?.let {
                val ratio = String.format(Locale.ROOT, "%.2f", asr.repeatMedianMs.toDouble() / it)
                Note("识别耗时 / 样音时长 = $ratio。1.00 代表处理时间等于音频时长。")
            }
        }
        result.translation?.let { OfflineTiming("文字翻译 · CPU", it) }
        if (result.request.speech && result.request.translation) OfflineTiming("识别到译文", result.total)
        Note("首轮含模型装载，第 2–4 轮复用推理上下文。系统文件缓存可能还在。计时不含收音、分句等待和游戏显示。")
        Note("固定样句：$OFFLINE_BENCHMARK_REFERENCE")
        result.transcript?.let { Note("识别：${it.text}") }
        result.translated?.let { Note("翻译：$it") }
    }
}

@Composable
private fun OfflineTiming(label: String, timing: BenchmarkTimings) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Note("首轮 ${seconds(timing.firstMs)} · 后三轮中位 ${seconds(timing.repeatMedianMs)} · 最慢 ${seconds(timing.repeatMaxMs)}")
}
