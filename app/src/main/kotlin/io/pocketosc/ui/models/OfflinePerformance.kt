package io.pocketosc.ui.models

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.translation.*
import io.pocketosc.ui.*

private object LocalImage : OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
internal fun OfflinePerformanceDialog(tools: PocketSession, initial: BenchmarkTarget? = null, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val session = remember(tools, initial) { BenchmarkSession(tools, scope, initial) }
    val inventory = BenchmarkInventory(tools)
    val list = rememberScrollState()
    val open = LocalOpenModels.current
    val picker = rememberLauncherForActivityResult(LocalImage, session::picked)
    val entry = session.target
    val back: (() -> Unit)? = if (entry != null && initial == null) ({
        if (session.running) session.cancel() else session.select(null)
    }) else null

    PocketModal(close, onBack = back) { dismiss ->
        val title = when (entry) {
            null -> R.string.bench_title
            is TrackingTest -> R.string.models_body
            is LanguageTest -> when (entry.selection.request) {
                BenchmarkRequest.ASR -> R.string.warm_asr
                BenchmarkRequest.MT -> R.string.warm_mt
                BenchmarkRequest.SPEECH_TRANSLATION -> R.string.bench_pair
            }
        }
        SheetHeader(stringResource(title), dismiss, back)
        AnimatedContent(entry, Modifier.fillMaxWidth().weight(1f, fill = false),
            contentKey = { it != null }, transitionSpec = {
                val direction = if (targetState == null) -1 else 1
                (fadeIn(tween(155, 55)) + slideInHorizontally(tween(230)) { direction * it / 6 }) togetherWith
                    (fadeOut(tween(125)) + slideOutHorizontally(tween(180)) { direction * -it / 7 }) using
                    SizeTransform { _, _ -> tween(235) }
            }, label = "Model test") { test ->
            val scroll = if (test == null) list else rememberScrollState()
            Column(Modifier.fillMaxWidth().animateContentSize(tween(205)).verticalScroll(scroll)
                .padding(start = 15.dp, top = 5.dp, end = 15.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp)) {
                when {
                    test == null -> BenchmarkList(tools, inventory, session) {
                        close()
                        open(ModelSection.VOICE)
                    }
                    !test.available(tools) -> Panel { Note(stringResource(R.string.bench_missing), error = true) }
                    else -> {
                        when (test) {
                            is LanguageTest -> LanguageOptions(tools, inventory, test.selection, session)
                            is TrackingTest -> PhotoOptions(test, session) {
                                try {
                                    picker.launch(arrayOf("image/*"))
                                } catch (_: ActivityNotFoundException) {
                                    session.pickerUnavailable()
                                } catch (_: SecurityException) {
                                    session.pickerUnavailable()
                                }
                            }
                        }
                        RunControls(tools, test, session)
                        session.score(test)?.let { PerformanceResult(it) }
                    }
                }
            }
        }
    }
}

private fun PocketSession.speechName(model: SpeechBackend) = modelName(model.component) + when {
    model.qnn -> " · QNN"
    model.gguf -> " · GGUF"
    else -> ""
}

private fun SpeechBackend.engine(device: GgufDevice) = if (qnn) "NPU" else device.label

private fun BenchmarkTarget.devices(): String = when (this) {
    is LanguageTest -> listOfNotNull(selection.speech?.engine(selection.speechDevice),
        selection.text?.let { selection.textDevice.label }).joinToString(" → ")
    is TrackingTest -> ""
}

@Composable
private fun BenchmarkList(tools: PocketSession, inventory: BenchmarkInventory, session: BenchmarkSession,
                          openModels: () -> Unit) {
    if (tools.components.checking) {
        Panel {
            Note(stringResource(R.string.status_checking))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    } else if (inventory.empty) {
        Panel {
            Note(stringResource(R.string.bench_empty))
            PrimaryAction(stringResource(R.string.models_center), icon = Glyph.Models, action = openModels)
        }
        return
    }
    if (!inventory.empty) Box(Modifier.padding(horizontal = 10.dp)) {
        Note(stringResource(R.string.bench_intro))
    }
    if (inventory.speech.isNotEmpty()) {
        SectionTitle(stringResource(R.string.warm_asr))
        Group {
            inventory.speech.forEachIndexed { index, model ->
                if (index > 0) RowDivider(true)
                val options = when {
                    model.qnn -> listOfNotNull("NPU", qnnDeviceSoc).joinToString(" · ")
                    model.gguf -> tools.offline.deviceOptions
                    else -> "CPU"
                }
                BenchmarkRow(session, inventory.recognition(model), tools.speechName(model),
                    options, Glyph.Voice, Color(0xff087e72))
            }
        }
    }
    if (inventory.text.isNotEmpty()) {
        SectionTitle(stringResource(R.string.warm_mt))
        Group {
            inventory.text.forEachIndexed { index, model ->
                if (index > 0) RowDivider(true)
                BenchmarkRow(session, inventory.translation(model), tools.modelName(model.component),
                    tools.offline.deviceOptions, Glyph.Translate, Color(0xff3375cb))
            }
        }
    }
    if (inventory.tracking.isNotEmpty()) {
        SectionTitle(stringResource(R.string.models_body))
        Group {
            inventory.tracking.forEachIndexed { index, model ->
                if (index > 0) RowDivider(true)
                BenchmarkRow(session, TrackingTest(model), model.label, "", Glyph.Body, Color(0xffb96122))
            }
        }
    }
    if (inventory.canPair) Group {
        BenchmarkRow(session, inventory.pair(), stringResource(R.string.bench_pair),
            stringResource(R.string.bench_pair_hint), Glyph.Chart, Color(0xff7963ce))
    }
}

@Composable
private fun BenchmarkRow(session: BenchmarkSession, entry: BenchmarkTarget, title: String, options: String,
                         icon: Glyph, tint: Color) {
    val recent = session.recent(entry)
    val hint = if (recent == null) options else listOfNotNull(recent.target.devices().ifBlank { null },
        stringResource(R.string.bench_median, duration(recent.timing.repeatMedianMs))).joinToString(" · ")
    ActionRow(title, subtitle = hint, icon = icon, tint = tint,
        onClick = { session.select(recent?.target ?: entry) })
}

@Composable
private fun LanguageOptions(tools: PocketSession, inventory: BenchmarkInventory, selection: BenchmarkSelection,
                            session: BenchmarkSession) {
    val models = tools.offline
    val pair = selection.request == BenchmarkRequest.SPEECH_TRANSLATION
    fun change(next: BenchmarkSelection) = session.select(LanguageTest(next))
    selection.speech?.let { speech ->
        StageOptions(Glyph.Voice, R.string.warm_asr, if (pair) inventory.speech else listOf(speech),
            speech, tools::speechName, { change(selection.copy(speech = it, speechDevice = models.preferredDevice(it))) },
            models, speech.gguf, selection.speechDevice, speech.engine(selection.speechDevice), !session.running) {
            change(selection.copy(speechDevice = it))
        }
    }
    selection.text?.let { text ->
        StageOptions(Glyph.Translate, R.string.warm_mt, if (pair) inventory.text else listOf(text),
            text, { tools.modelName(it.component) }, { change(selection.copy(text = it, textDevice = models.preferredDevice(it))) },
            models, true, selection.textDevice, selection.textDevice.label, !session.running) {
            change(selection.copy(textDevice = it))
        }
    }
}

@Composable
private fun <T> StageOptions(icon: Glyph, task: Int, choices: List<T>, model: T, name: (T) -> String, select: (T) -> Unit,
                              models: OfflineModels, gguf: Boolean, device: GgufDevice, deviceName: String,
                              enabled: Boolean, chooseDevice: (GgufDevice) -> Unit) {
    var expanded by remember(model, enabled) { mutableStateOf(false) }
    val multiple = choices.size > 1
    val adjustable = gguf && models.devices.size > 1
    val taskName = stringResource(task)
    val caption = listOfNotNull(taskName.takeIf { multiple }, deviceName.takeUnless { adjustable }).joinToString(" · ")
    Group {
        ActionRow(name(model), subtitle = caption, icon = icon,
            tint = if (icon == Glyph.Translate) Color(0xff3375cb) else Color(0xff087e72),
            enabled = enabled, onClick = if (multiple) ({ expanded = !expanded }) else null) {
            if (multiple) Symbol(Glyph.Down, Modifier.rotate(if (expanded) 180f else 0f),
                size = 19.dp, tint = MaterialTheme.colorScheme.primary)
        }
        Disclosure(multiple && expanded && enabled) {
            Column(Modifier.selectableGroup().fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                for (choice in choices) CompactChoice(choice == model, Modifier.fillMaxWidth(),
                    alignment = Alignment.CenterStart, onClick = {
                        expanded = false
                        if (choice != model) select(choice)
                    }) { Text(name(choice)) }
            }
        }
        if (adjustable) Row(Modifier.fillMaxWidth().selectableGroup()
            .padding(start = 14.dp, end = 14.dp, top = 3.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            for (option in models.devices) key(option) {
                CompactChoice(option.label, option == device, Modifier.weight(1f)
                    .semantics { contentDescription = "$taskName · ${option.label}" }, enabled) {
                    if (option != device) chooseDevice(option)
                }
            }
        }
    }
}

@Composable
private fun PhotoOptions(test: TrackingTest, session: BenchmarkSession, pick: () -> Unit) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            GlyphTile(Glyph.Body, Color(0xffb96122))
            Text(test.model.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
        Note(stringResource(R.string.bench_pose_hint))
        OutlinedButton(onClick = pick, enabled = !session.running, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (session.photo == null) R.string.bench_image else R.string.bench_image_change))
        }
    }
}

@Composable
private fun RunControls(tools: PocketSession, test: BenchmarkTarget, session: BenchmarkSession) {
    if (session.running) {
        Panel {
            val round = session.round
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Note(when {
                    session.stopping -> stringResource(R.string.bench_stopping)
                    round == 0 -> stringResource(R.string.bench_loading)
                    else -> stringResource(R.string.bench_round, round, OFFLINE_BENCHMARK_ROUNDS,
                        stringResource(session.step))
                })
            }
            if (round == 0 || session.stopping) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator({ (round - 1f) / OFFLINE_BENCHMARK_ROUNDS }, Modifier.fillMaxWidth())
            PrimaryAction(stringResource(R.string.bench_cancel), enabled = !session.stopping,
                icon = Glyph.Stop, stop = true, action = session::cancel)
        }
        return
    }
    val message = session.message
    val explanation = when {
        tools.ui.cameraOpen -> R.string.bench_camera
        tools.offline.switching -> R.string.models_switching
        session.blocked -> R.string.bench_busy
        message != 0 -> message
        test is TrackingTest -> 0
        else -> when ((test as LanguageTest).selection.request) {
            BenchmarkRequest.ASR -> R.string.bench_speech
            BenchmarkRequest.MT -> R.string.bench_mt
            BenchmarkRequest.SPEECH_TRANSLATION -> R.string.bench_pair_sample
        }
    }
    if (explanation != 0) Box(Modifier.padding(horizontal = 9.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        Note(stringResource(explanation), error = message != 0 && message != R.string.bench_cancelled)
    }
    val ready = !session.blocked && (test !is TrackingTest || session.photo != null)
    PrimaryAction(stringResource(if (session.score(test) == null) R.string.bench_start else R.string.bench_again),
        enabled = ready, icon = Glyph.Chart, action = session::start)
}
