package io.pocketosc.ui.models

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.R
import io.pocketosc.translation.*
import io.pocketosc.ui.Note
import io.pocketosc.ui.Panel
import java.util.Locale

/** Keep millisecond precision for short translation and pose runs. */
internal fun duration(ms: Long) = if (ms < 1000) "$ms ms" else String.format(Locale.ROOT, "%.2f s", ms / 1000.0)

@Composable
internal fun PerformanceResult(score: BenchmarkScore) {
    val pair = score.target.id == null
    Panel {
        Text(stringResource(if (pair) R.string.bench_total else R.string.bench_results),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Measurements(score.timing)
        when (score) {
            is TrackingScore -> {
                val pose = score.result
                Note(stringResource(R.string.bench_joints, pose.joints, pose.width, pose.height))
                Note(stringResource(R.string.bench_pose_detail))
            }
            is LanguageScore -> {
                val result = score.result
                if (pair) {
                    result.recognition?.let { StageTiming(R.string.warm_asr, result.recognitionDevice, it) }
                    result.translation?.let { StageTiming(R.string.warm_mt, result.translationDevice, it) }
                } else (result.recognitionDevice ?: result.translationDevice)?.let { Note(it) }
                result.recognition?.let { asr ->
                    result.audioMs?.takeIf { it > 0 }?.let { length ->
                        val ratio = String.format(Locale.ROOT, "%.2f", asr.repeatMedianMs.toDouble() / length)
                        Note(stringResource(R.string.bench_duration, duration(length)) + " · " +
                            stringResource(R.string.bench_ratio, ratio))
                    }
                }
                Note(stringResource(R.string.bench_detail))
            }
        }
    }
    if (score is LanguageScore) {
        val result = score.result
        Panel {
            SampleLine(stringResource(R.string.bench_sample), OFFLINE_BENCHMARK_REFERENCE)
            result.transcript?.let { SampleLine(stringResource(R.string.warm_asr), it.text) }
            result.translated?.let { SampleLine(stringResource(R.string.warm_mt), it) }
        }
    }
}

@Composable
private fun SampleLine(label: String, text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Note(text)
    }
}

@Composable
private fun StageTiming(stage: Int, device: String?, timing: BenchmarkTimings) {
    SampleLine(listOfNotNull(stringResource(stage), device).joinToString(" · "),
        stringResource(R.string.bench_time, duration(timing.firstMs), duration(timing.repeatMedianMs),
            duration(timing.repeatMaxMs)))
}

@Composable
private fun Measurements(timing: BenchmarkTimings) {
    val labels = listOf(R.string.bench_first, R.string.bench_typical, R.string.bench_slowest)
    val values = listOf(timing.firstMs, timing.repeatMedianMs, timing.repeatMaxMs)
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth / LocalDensity.current.fontScale < 244.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in labels.indices) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(labels[i]), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Text(duration(values[i]), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                        color = if (i == 1) colors.primary else colors.onSurface)
                }
            }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in labels.indices) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(duration(values[i]), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    color = if (i == 1) colors.primary else colors.onSurface)
                Note(stringResource(labels[i]))
            }
        }
    }
}
