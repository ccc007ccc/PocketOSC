package io.pocketosc.ui.models

import android.net.Uri
import androidx.compose.runtime.*
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.pose.*
import io.pocketosc.translation.*
import kotlinx.coroutines.*

/** Single-model tests use the component ID. All pairs share one entry in the list,
 * but results are keyed by the exact models and devices used for a run. */
internal sealed interface BenchmarkTarget {
    val id: String?
    fun available(tools: PocketSession): Boolean
}

internal data class LanguageTest(val selection: BenchmarkSelection) : BenchmarkTarget {
    override val id get() = when (selection.request) {
        BenchmarkRequest.ASR -> selection.speech?.component
        BenchmarkRequest.MT -> selection.text?.component
        BenchmarkRequest.SPEECH_TRANSLATION -> null
    }
    override fun available(tools: PocketSession) = with(tools.offline) {
        selection.available(readyDevices, ::backendReady, ::textReady)
    }
}

internal data class TrackingTest(val model: PoseModels) : BenchmarkTarget {
    override val id get() = model.componentId
    override fun available(tools: PocketSession) = tools.models.ready(model)
}

/** Read the observable component states, including all runtime dependencies. */
internal class BenchmarkInventory(tools: PocketSession) {
    private val models = tools.offline
    val speech = SpeechBackend.entries.filter(models::backendReady)
    val text = TextModel.entries.filter(models::textReady)
    val tracking = PoseModels.values().filter(tools.models::ready)
    val empty get() = speech.isEmpty() && text.isEmpty() && tracking.isEmpty()
    val canPair get() = speech.isNotEmpty() && text.isNotEmpty()

    fun defaultDevice(model: SpeechBackend) = readyDevice(models.preferredDevice(model))
    fun defaultDevice(model: TextModel) = readyDevice(models.preferredDevice(model))
    private fun readyDevice(device: GgufDevice) = if (device in models.readyDevices) device else GgufDevice.CPU

    fun recognition(model: SpeechBackend) = LanguageTest(BenchmarkSelection(
        speech = model, speechDevice = defaultDevice(model)))
    fun translation(model: TextModel) = LanguageTest(BenchmarkSelection(
        text = model, textDevice = defaultDevice(model)))
    fun pair(): LanguageTest {
        val asr = models.speechBackend.takeIf { it in speech } ?: speech.first()
        val mt = models.textModel.takeIf { it in text } ?: text.first()
        return LanguageTest(BenchmarkSelection(asr, mt, defaultDevice(asr), defaultDevice(mt)))
    }
}

internal sealed interface BenchmarkScore {
    val target: BenchmarkTarget
    val timing: BenchmarkTimings
}

internal data class LanguageScore(override val target: LanguageTest, val result: BenchmarkResult) : BenchmarkScore {
    override val timing get() = result.total
}

internal data class TrackingScore(override val target: TrackingTest, val result: PoseBenchmarkResult) : BenchmarkScore {
    override val timing get() = result.timing
}

/** Owned solely by the open sheet. No persisted settings, cloud routes or retained photo permissions. */
internal class BenchmarkSession(
    private val tools: PocketSession,
    private val scope: CoroutineScope,
    initial: BenchmarkTarget?,
) {
    var target by mutableStateOf(initial)
        private set
    private val scores = mutableStateListOf<BenchmarkScore>()
    var photo by mutableStateOf<Uri?>(null)
        private set
    var message by mutableIntStateOf(0)
        private set
    var round by mutableIntStateOf(0)
        private set
    var step by mutableIntStateOf(0)
        private set
    var stopping by mutableStateOf(false)
        private set
    private var job: Job? = null
    var running by mutableStateOf(false)
        private set
    val blocked get() = tools.offlineBenchmarkBlocked || tools.ui.cameraOpen

    fun recent(entry: BenchmarkTarget) = scores.firstOrNull {
        it.target.id == entry.id && it.target.available(tools)
    }

    fun score(entry: BenchmarkTarget) = scores.firstOrNull { it.target == entry }

    fun select(entry: BenchmarkTarget?) {
        if (running) return
        target = entry
        message = 0
    }

    fun picked(uri: Uri?) {
        if (running || target !is TrackingTest || uri == null) return
        scores.removeAll { it is TrackingScore }
        photo = uri
        message = 0
    }

    fun pickerUnavailable() { message = R.string.bench_picker_missing }

    fun cancel() {
        if (running) {
            stopping = true
            job?.cancel()
        }
    }

    fun start() {
        val entry = target ?: return
        if (running || blocked || !entry.available(tools)) return
        val image = photo
        if (entry is TrackingTest && image == null) return
        message = 0
        round = 0
        scores.removeAll { it.target == entry }
        running = true
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val score = when (entry) {
                    is LanguageTest -> LanguageScore(entry,
                        tools.offline.benchmarkOfflineModels(entry.selection) {
                            step = if (it.step == BenchmarkStep.ASR) R.string.warm_asr else R.string.warm_mt
                            round = it.round
                        })
                    is TrackingTest -> TrackingScore(entry,
                        tools.benchmarkTracking(entry.model, checkNotNull(image)) {
                            step = R.string.models_body
                            round = it
                        })
                }
                ensureActive()
                if (score is TrackingScore && score.result.joints == 0) message = R.string.bench_no_pose
                else scores.add(0, score)
            } catch (cancel: CancellationException) {
                message = R.string.bench_cancelled
                throw cancel
            } catch (_: PoseBenchmarkImageException) {
                photo = null
                message = R.string.bench_image_error
            } catch (_: Exception) {
                message = R.string.bench_error
            } finally {
                stopping = false
                running = false
            }
        }
    }
}
