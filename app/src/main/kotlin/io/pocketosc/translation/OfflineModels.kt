package io.pocketosc.translation

import android.app.Application
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.core.content.edit
import io.pocketosc.AppComponents
import io.pocketosc.components.ComponentLibrary
import io.pocketosc.components.Phase
import kotlinx.coroutines.*

/** One owner for backend selection, engine retention, removal and exclusive benchmarks.
 * All policy transitions run on the session dispatcher. Native calls dispatch to IO. */
internal class OfflineModels(
    private val app: Application,
    private val prefs: SharedPreferences,
    private val components: ComponentLibrary,
    private val scope: CoroutineScope,
    private val occupied: () -> Boolean,
    private val captioning: () -> Boolean,
    private val translating: () -> Boolean,
) {
    private val repository = AppComponents.get(app)
    val translator = HyTranslator(repository, scope)
    private val cpuRecognizer = QwenRecognizer(repository, scope)
    private val qnnRecognizer = QnnRecognizer(app, repository, scope)
    private val cpuWarmup = Warmup(scope, cpuRecognizer::retainWarm, cpuRecognizer::warm)
    private val qnnWarmup = Warmup(scope, qnnRecognizer::retainWarm, qnnRecognizer::warm)
    val recommended get() = if (backendSupported(SpeechBackend.QNN)) SpeechBackend.QNN else SpeechBackend.CPU
    var speechBackend by mutableStateOf(SpeechBackend.entries.firstOrNull {
        prefs.getString("speechBackend", null) == it.name && backendSupported(it)
    } ?: recommended)
        private set
    val recognizer get() = recognizer(speechBackend)
    private val mtWarmup = Warmup(scope, translator::retainWarm, translator::warm)
    private var warmForeground by mutableStateOf(false)
    private var asrAutoWarm by mutableStateOf(prefs.getBoolean("asrAutoWarm", false))
    private var mtAutoWarm by mutableStateOf(prefs.getBoolean("mtAutoWarm", false))
    private var suppressWarmup by mutableStateOf(false)
    var benchmarkRunning by mutableStateOf(false)
        private set
    private var switchingSpeechBackend by mutableStateOf(false)
    private var benchmarkJob: Job? = null

    private var removing by mutableStateOf<String?>(null)

    fun observe() {
        scope.launch {
            snapshotFlow {
                Policy(warmForeground, asrAutoWarm, mtAutoWarm, speechBackend, dictationReady, translationModelReady,
                    modelWorkActive, suppressWarmup, captioning(), components[ASR_COMPONENT].phase,
                    components[ASR_QNN_COMPONENT].phase)
            }.collect { state ->
                // A previously installed CPU model should keep working on an upgraded device.
                // Never switch an active request or override a usable explicit selection.
                if (!modelWorkActive && !dictationReady &&
                    state.cpu != Phase.CHECKING && state.qnn != Phase.CHECKING &&
                    components[speechBackend.component].phase == Phase.MISSING) {
                    SpeechBackend.entries.firstOrNull(::backendReady)?.let { selectSpeechBackend(it) }
                }
                reconcileWarmup()
            }
        }
    }

    private data class Policy(
        val foreground: Boolean, val asrAuto: Boolean, val mtAuto: Boolean,
        val backend: SpeechBackend, val asrReady: Boolean, val mtReady: Boolean,
        val busy: Boolean, val suppressed: Boolean, val captions: Boolean, val cpu: Phase, val qnn: Phase,
    )

    fun foreground(visible: Boolean) {
        if (visible) suppressWarmup = false
        warmForeground = visible
        reconcileWarmup()
    }

    fun cancelBenchmark() { benchmarkJob?.cancel() }

    fun stop() {
        cancelBenchmark()
        suppressWarmup = true
        cpuWarmup.clear()
        qnnWarmup.clear()
        mtWarmup.clear()
        cpuRecognizer.unload()
        qnnRecognizer.unload()
        translator.unload()
    }

    private fun recognizer(backend: SpeechBackend): OfflineRecognizer = when (backend) {
        SpeechBackend.CPU -> cpuRecognizer
        SpeechBackend.QNN -> qnnRecognizer
    }

    private fun speechWarmup(backend: SpeechBackend) = when (backend) {
        SpeechBackend.CPU -> cpuWarmup
        SpeechBackend.QNN -> qnnWarmup
    }

    fun backendSupported(backend: SpeechBackend) = when (backend) {
        SpeechBackend.CPU -> CpuNative.available
        SpeechBackend.QNN -> components.catalog.plan(ASR_QNN_COMPONENT).all {
            components.catalog[it].incompatibility.isEmpty()
        }
    }
    fun backendReady(backend: SpeechBackend) = backendSupported(backend) && components[backend.component].ready
    val dictationReady get() = !switchingSpeechBackend && removing != speechBackend.component && backendReady(speechBackend)
    val speechReady get() = dictationReady && translationModelReady
    val translationModelReady get() = removing != MT_COMPONENT && CpuNative.available && components[MT_COMPONENT].ready
    val offlineBenchmarkBlocked get() = benchmarkRunning || switchingSpeechBackend || removing != null || captioning() || occupied()
    private val modelWorkActive get() = offlineBenchmarkBlocked

    suspend fun benchmarkOfflineModels(request: BenchmarkRequest, backend: SpeechBackend,
                                       update: (BenchmarkProgress) -> Unit): BenchmarkResult {
        check(!offlineBenchmarkBlocked)
        check(!request.speech || backendReady(backend))
        check(!request.translation || translationModelReady)
        benchmarkJob = currentCoroutineContext().job
        benchmarkRunning = true
        try {
            reconcileWarmup()
            val pcm = if (request.speech) loadOfflineBenchmarkAudio(app) else null
            val speech = recognizer(backend)
            val measure: suspend () -> BenchmarkResult = {
                if (request.translation) mtWarmup.unloadForBenchmark(translator::unloadAndWait)
                runOfflineBenchmark(speech, translator, request, pcm, update)
            }
            if (!request.speech) return measure()
            return speechWarmup(speechBackend).withBenchmarkRecognizer(recognizer, speech, measure)
        } finally {
            benchmarkJob = null
            benchmarkRunning = false
            reconcileWarmup()
        }
    }

    private fun reconcileWarmup() {
        // An explicitly started caption session may run in the background. Prepare
        // its two engines while waiting for the game, even if auto-warm is off.
        val session = captioning() && !suppressWarmup
        val foreground = (warmForeground || session) && !suppressWarmup
        val blocked = if (session) benchmarkRunning || removing != null else modelWorkActive
        cpuWarmup.reconcile(foreground, speechBackend == SpeechBackend.CPU && dictationReady, asrAutoWarm || session, blocked)
        qnnWarmup.reconcile(foreground, speechBackend == SpeechBackend.QNN && dictationReady, asrAutoWarm || session, blocked)
        mtWarmup.reconcile(foreground, translationModelReady, mtAutoWarm || session, blocked)
    }

    fun selectSpeechBackend(backend: SpeechBackend): Boolean {
        if (backend == speechBackend) return true
        if (modelWorkActive || !backendReady(backend)) return false
        val previous = speechBackend
        val previousModel = recognizer
        switchingSpeechBackend = true
        speechBackend = backend
        prefs.edit { putString("speechBackend", backend.name) }
        speechWarmup(previous).clear()
        scope.launch {
            try { previousModel.unloadAndWait() }
            finally {
                switchingSpeechBackend = false
                reconcileWarmup()
            }
        }
        reconcileWarmup()
        return true
    }

    fun autoWarm(speech: Boolean) = if (speech) asrAutoWarm else mtAutoWarm
    fun warmState(speech: Boolean) = if (speech) recognizer.warmState else translator.warmState
    fun canWarm(speech: Boolean) = warmForeground && !modelWorkActive &&
        if (speech) dictationReady else translationModelReady

    fun setAutoWarm(speech: Boolean, enabled: Boolean) {
        if (speech) asrAutoWarm = enabled else mtAutoWarm = enabled
        prefs.edit { putBoolean(if (speech) "asrAutoWarm" else "mtAutoWarm", enabled) }
        suppressWarmup = false
        reconcileWarmup()
    }

    fun warmManually(speech: Boolean) {
        if (!canWarm(speech) || autoWarm(speech) && warmState(speech).value != WarmState.FAILED) return
        suppressWarmup = false
        (if (speech) speechWarmup(speechBackend) else mtWarmup).requestManual()
        reconcileWarmup()
    }

    suspend fun removeOfflineModel(id: String): Boolean {
        if (modelWorkActive || id == MT_COMPONENT && translating() || !components[id].removable) return false
        removing = id
        try {
            when (id) {
                ASR_COMPONENT -> { cpuWarmup.clear(); cpuRecognizer.unloadAndWait() }
                ASR_QNN_COMPONENT -> { qnnWarmup.clear(); qnnRecognizer.unloadAndWait() }
                MT_COMPONENT -> { mtWarmup.clear(); translator.unloadAndWait() }
                else -> return false
            }
            return !occupied() && !captioning() && (id != MT_COMPONENT || !translating()) && components.remove(id)
        } finally {
            removing = null
            reconcileWarmup()
        }
    }
}
