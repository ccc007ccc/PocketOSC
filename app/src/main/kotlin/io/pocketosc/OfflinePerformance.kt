package io.pocketosc

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.pocketosc.translation.*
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
    var failed by remember { mutableStateOf(false) }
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
        failed = false
        progress = null
        job = scope.launch {
            try {
                result = tools.offline.benchmarkOfflineModels(mode, backend) { progress = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            } finally {
                running = false
                canceling = false
                progress = null
            }
        }
    }
    PocketSheet(stringResource(R.string.bench_title), ::dismiss) {
        Panel {
            Text(stringResource(R.string.bench_backend), style = MaterialTheme.typography.titleMedium)
            if (modes.size > 1) FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (choice in modes) CompactChoice(notice(choice.label), mode == choice, enabled = !running) {
                    mode = choice
                    result = null
                    failed = false
                }
            }
            if (mode.speech) {
                val choices = SpeechBackend.entries.filter(tools::backendSupported)
                if (choices.size > 1) Segments(choices.map { it.title }, choices.indexOf(backend), enabled = !running) {
                    backend = choices[it]
                    result = null
                    failed = false
                }
                else Note(stringResource(R.string.warm_asr) + " · " + backend.title)
            }
            if (mode.translation) Note(stringResource(R.string.warm_mt) + " · CPU")
            Note(stringResource(if (mode.speech) R.string.bench_speech else R.string.bench_mt))
            when {
                !ready -> Note(stringResource(R.string.bench_missing))
                busy && !running -> Note(stringResource(R.string.bench_busy))
            }
            if (running) {
                val step = progress
                if (step == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator({ (step.round - 1f) / step.rounds }, Modifier.fillMaxWidth())
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Note(when {
                        canceling -> stringResource(R.string.bench_stopping)
                        step != null -> stringResource(R.string.bench_round, step.round, step.rounds, notice(step.step.label))
                        else -> stringResource(R.string.bench_loading)
                    })
                }
                PrimaryAction(stringResource(R.string.bench_cancel), enabled = !canceling, icon = Glyph.Stop,
                    stop = true, action = ::cancel)
            } else PrimaryAction(stringResource(R.string.bench_start), enabled = ready && !busy,
                icon = Glyph.Chart, action = ::start)
            if (failed) Note(stringResource(R.string.bench_error), error = true)
        }
        result?.let { OfflinePerformanceResult(it, backend) }
    }
}

private fun seconds(ms: Long) = String.format(Locale.ROOT, "%.2f s", ms / 1_000.0)

@Composable
private fun OfflinePerformanceResult(result: BenchmarkResult, backend: SpeechBackend) {
    Panel {
        Text(stringResource(R.string.bench_results), style = MaterialTheme.typography.titleMedium)
        result.audioMs?.let { Note(stringResource(R.string.bench_duration, seconds(it))) }
        val asr = result.recognition
        if (asr != null) {
            OfflineTiming(stringResource(R.string.warm_asr) + " · " + backend.title, asr)
            result.audioMs?.takeIf { it > 0 }?.let {
                val ratio = String.format(Locale.ROOT, "%.2f", asr.repeatMedianMs.toDouble() / it)
                Note(stringResource(R.string.bench_ratio, ratio))
            }
        }
        result.translation?.let { OfflineTiming(stringResource(R.string.warm_mt) + " · CPU", it) }
        if (result.request.speech && result.request.translation) OfflineTiming(stringResource(R.string.bench_total), result.total)
        Note(stringResource(R.string.bench_detail))
    }
    Panel {
        Text(stringResource(R.string.bench_sample), fontWeight = FontWeight.SemiBold)
        Note(OFFLINE_BENCHMARK_REFERENCE)
        result.transcript?.let {
            Text(stringResource(R.string.warm_asr), fontWeight = FontWeight.SemiBold)
            Note(it.text)
        }
        result.translated?.let {
            Text(stringResource(R.string.warm_mt), fontWeight = FontWeight.SemiBold)
            Note(it)
        }
    }
}

@Composable
private fun OfflineTiming(label: String, timing: BenchmarkTimings) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Note(stringResource(R.string.bench_time, seconds(timing.firstMs), seconds(timing.repeatMedianMs),
        seconds(timing.repeatMaxMs)))
}
