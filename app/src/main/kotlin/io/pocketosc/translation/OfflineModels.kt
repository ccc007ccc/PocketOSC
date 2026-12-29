package io.pocketosc.translation

import android.app.ActivityManager
import android.app.Application
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.core.content.edit
import io.pocketosc.AppComponents
import io.pocketosc.BuildConfig
import io.pocketosc.components.ComponentLibrary
import io.pocketosc.components.GGUF_HTP_RUNTIME
import io.pocketosc.components.Phase
import io.pocketosc.extensions.ExtensionRecognizer
import io.pocketosc.extensions.ExtensionTranslator
import io.pocketosc.extensions.TranslationRequest
import io.pocketosc.extensions.TranslationResult
import kotlinx.coroutines.*

internal data class ModelPair(val speech: SpeechBackend, val text: TextModel) {
    val ids get() = listOf(speech.component, text.component)
}

/** Recover saved devices independently of the weights. Either task may be uninstalled. */
internal fun recoverDevices(speech: GgufDevice, text: GgufDevice, available: Collection<GgufDevice>):
    Pair<GgufDevice, GgufDevice>? {
    if (speech in available && text in available) return null
    fun recover(device: GgufDevice) = if (device in available) device else GgufDevice.CPU
    return recover(speech) to recover(text)
}

/** One selection per task. Every available GGUF device shares the same files. */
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
    val gpuSupported = app.hasVulkan()
    val npuDownloadId = components.runtimes.firstOrNull { it.id == GGUF_HTP_RUNTIME }?.id
    val npuSupported = HexagonKernels.architecture != null && (BuildConfig.HEXAGON || npuDownloadId != null)
    val npuReady get() = npuSupported && (npuDownloadId == null || components[npuDownloadId].ready)
    val npuSelected get() = speechDevice == GgufDevice.HEXAGON || textDevice == GgufDevice.HEXAGON
    val devices = buildList {
        add(GgufDevice.CPU)
        if (gpuSupported) add(GgufDevice.VULKAN)
        if (npuSupported) add(GgufDevice.HEXAGON)
    }
    val readyDevices get() = if (npuReady) devices else devices.filterNot { it == GgufDevice.HEXAGON }
    val deviceOptions = devices.joinToString(" / ") { it.label }
    val hexagonLabel get() = "NPU · Hexagon V" + HexagonKernels.architecture
    val recommendNpu = npuSupported && qnnDeviceSoc == "SM8750"
    private val memory = ActivityManager.MemoryInfo().also {
        app.getSystemService(ActivityManager::class.java).getMemoryInfo(it)
    }.totalMem
    val lowMemory = memory < 5_500_000_000L
    val recommended = when {
        lowMemory && backendSupported(SpeechBackend.SENSE_VOICE) -> SpeechBackend.SENSE_VOICE
        qnnDeviceSoc == "SM8750" && backendSupported(SpeechBackend.QNN_LITE) ->
            if (memory >= 10_000_000_000L) SpeechBackend.QNN else SpeechBackend.QNN_LITE
        else -> SpeechBackend.CPU_LITE
    }
    // Keep the original Hy-MT3 Q4 quality on every device. Q3 is opt-in.
    val recommendedText = TextModel.STANDARD
    val suggested get() = ModelPair(recommended, recommendedText)
    val compact get() = ModelPair(SpeechBackend.SENSE_VOICE, TextModel.LIGHT)
    private data class Speech(val model: SpeechBackend, val device: GgufDevice)
    private data class Text(val model: TextModel, val device: GgufDevice)
    private fun savedDevice(key: String): GgufDevice {
        val saved = devices.firstOrNull { it.name == prefs.getString(key, null) } ?: return GgufDevice.CPU
        // Do not stall CPU inference on a device without the optional download.
        // Existing installs still have to pass the normal full digest scan.
        if (saved == GgufDevice.HEXAGON && npuDownloadId != null &&
            !repository[npuDownloadId].installed.isDirectory) return GgufDevice.CPU
        return saved
    }
    private val savedSpeech = SpeechBackend.entries.firstOrNull {
        it.name == prefs.getString("speechBackend", null) && backendSupported(it)
    } ?: recommended
    private var asr by mutableStateOf(Speech(savedSpeech, if (savedSpeech.gguf)
        savedDevice("speechDevice") else GgufDevice.CPU))
    private var mt by mutableStateOf(Text(TextModel.entries.firstOrNull {
        it.name == prefs.getString("textModel", null)
    } ?: recommendedText, savedDevice("textDevice")))
    val speechBackend get() = asr.model
    val speechDevice get() = asr.device
    val textModel get() = mt.model
    val textDevice get() = mt.device
    fun preferredDevice(model: SpeechBackend) = if (model == speechBackend) speechDevice else GgufDevice.CPU
    fun preferredDevice(model: TextModel) = if (model == textModel) textDevice else GgufDevice.CPU
    val speechLabel get() = if (speechBackend.gguf)
        "${speechDevice.label} · GGUF · " + speechBackend.title.substringAfter(" · ") else speechBackend.title
    val textLabel get() = textDevice.label + " · Hy-MT3 1.8B " + textModel.title.substringBefore('_')
    private val speechEngines = mutableMapOf<Speech, OfflineRecognizer>()
    private val textEngines = mutableMapOf<Text, GgufTranslator>()
    private fun engine(key: Speech) = speechEngines.getOrPut(key) {
        when (key.model) {
            SpeechBackend.CPU, SpeechBackend.CPU_LITE -> QwenRecognizer(repository, scope, key.model,
                key.device.takeUnless { it == GgufDevice.CPU }?.let { Accelerator(app, it) })
            SpeechBackend.QNN, SpeechBackend.QNN_LITE -> QnnRecognizer(app, repository, scope, key.model)
            SpeechBackend.SENSE_VOICE -> SenseVoiceRecognizer(repository, scope)
        }
    }
    val recognizer get() = engine(asr)
    private fun engine(key: Text) = textEngines.getOrPut(key) {
        GgufTranslator(repository, scope, key.model,
            key.device.takeUnless { it == GgufDevice.CPU }?.let { Accelerator(app, it) })
    }
    val translator get() = engine(mt)
    private fun speechWarmup() = Warmup(scope, recognizer::retainWarm, recognizer::warm)
    private fun textWarmup() = Warmup(scope, translator::retainWarm, translator::warm)
    private var asrWarmup = speechWarmup()
    private var mtWarmup = textWarmup()
    private var warmForeground by mutableStateOf(false)
    private var asrAutoWarm by mutableStateOf(prefs.getBoolean("asrAutoWarm", false))
    private var mtAutoWarm by mutableStateOf(prefs.getBoolean("mtAutoWarm", false))
    private var suppressWarmup by mutableStateOf(false)
    var benchmarkRunning by mutableStateOf(false)
        private set
    var switching by mutableStateOf(false)
        private set
    var checkingModel by mutableStateOf("")
        private set
    var cancellingCheck by mutableStateOf(false)
        private set
    var failedModel by mutableStateOf("")
        private set
    var checkDevice by mutableStateOf(GgufDevice.CPU)
        private set
    private var switchJob: Job? = null
    private var benchmarkJob: Job? = null
    private var removing by mutableStateOf<String?>(null)
    private var useSpeech by mutableStateOf(true)
    private var useText by mutableStateOf(true)

    fun observe() {
        scope.launch {
            snapshotFlow {
                Policy(asr, mt, dictationReady, translationModelReady, npuReady, offlineBenchmarkBlocked,
                    captioning(), components.checking, useSpeech, useText,
                    SpeechBackend.entries.map { components[it.component].phase },
                    TextModel.entries.map { components[it.component].phase })
            }.collect {
                // Finish scanning before choosing an installed fallback. Keep usable user selections.
                if (!offlineBenchmarkBlocked && !components.checking) {
                    recoverDevices(speechDevice, textDevice, readyDevices)?.let { (speech, text) ->
                        applySelection(asr.copy(device = speech), mt.copy(device = text)) {}
                    }
                    // An installed model missing only its runtime stays selected.
                    // The setup action can then offer just the missing dependency.
                    if (!dictationReady && !components[speechBackend.component].installed &&
                        components[speechBackend.component].phase == Phase.MISSING) {
                        (listOf(recommended) + SpeechBackend.entries).firstOrNull(::backendReady)?.let { selectSpeechBackend(it) }
                    }
                    if (!translationModelReady && !components[textModel.component].installed &&
                        components[textModel.component].phase == Phase.MISSING) {
                        (listOf(recommendedText) + TextModel.entries).firstOrNull(::textReady)?.let { selectTextModel(it) }
                    }
                }
                reconcileWarmup()
            }
        }
    }

    private data class Policy(
        val speech: Speech, val text: Text, val speechReady: Boolean, val textReady: Boolean,
        val npuReady: Boolean, val busy: Boolean,
        val captions: Boolean, val checking: Boolean, val localSpeech: Boolean, val localText: Boolean,
        val speechPhases: List<Phase>, val textPhases: List<Phase>,
    )

    fun foreground(visible: Boolean) {
        if (visible) suppressWarmup = false
        warmForeground = visible
        reconcileWarmup()
    }

    fun localTasks(speech: Boolean, text: Boolean) {
        if (!speech && useSpeech) scope.launch { recognizer.unloadAndWait() }
        if (!text && useText) translator.unload()
        useSpeech = speech
        useText = text
        reconcileWarmup()
    }

    fun cancelBenchmark() { benchmarkJob?.cancel() }

    fun cancelCheck() {
        if (checkingModel.isEmpty() || cancellingCheck) return
        cancellingCheck = true
        switchJob?.cancel()
    }

    fun stop() {
        cancelBenchmark()
        cancelCheck()
        suppressWarmup = true
        asrWarmup.clear()
        mtWarmup.clear()
        speechEngines.values.toList().forEach { engine -> scope.launch { engine.unloadAndWait() } }
        textEngines.values.forEach { it.unload() }
    }

    fun backendSupported(backend: SpeechBackend): Boolean {
        return components.catalog.plan(backend.component).all { components.catalog[it].incompatibility.isEmpty() }
    }

    fun backendReady(backend: SpeechBackend) = backendSupported(backend) && components[backend.component].ready
    fun textReady(model: TextModel) = components[model.component].ready

    /** A separately owned engine instance for extension routing. It shares verified model files
     * with the official engine but never changes or borrows its selected model/device. */
    fun extensionRecognizer(backend: SpeechBackend): ExtensionRecognizer? {
        if (!backendReady(backend)) return null
        val engine: OfflineRecognizer = when (backend) {
            SpeechBackend.CPU, SpeechBackend.CPU_LITE -> QwenRecognizer(repository, scope, backend)
            SpeechBackend.QNN, SpeechBackend.QNN_LITE -> QnnRecognizer(app, repository, scope, backend)
            SpeechBackend.SENSE_VOICE -> SenseVoiceRecognizer(repository, scope)
        }
        return BufferedExtensionRecognizer(
            recognize = { _, segment -> engine.recognize(segment) },
            closeEngine = { scope.launch { engine.unloadAndWait() } },
        )
    }

    fun extensionTranslator(model: TextModel): ExtensionTranslator? {
        if (!textReady(model)) return null
        val engine = GgufTranslator(repository, scope, model)
        return BufferedExtensionTranslator(
            translate = { request: TranslationRequest ->
                val text = engine.translate(TranslationLine(request.sourceLanguage ?: "und", request.text),
                    request.targetLanguage)
                TranslationResult(text, request.sourceLanguage, request.targetLanguage)
            },
            closeEngine = engine::unload,
        )
    }

    val dictationReady get() = !switching && removing != speechBackend.component && backendReady(speechBackend) &&
        (speechDevice != GgufDevice.HEXAGON || npuReady)
    val speechReady get() = dictationReady && translationModelReady
    val translationModelReady get() = !switching && removing != textModel.component && textReady(textModel) &&
        (textDevice != GgufDevice.HEXAGON || npuReady)
    val offlineBenchmarkBlocked get() = benchmarkRunning || switching || removing != null || captioning() || occupied()

    /** Claim the same main-thread reservation for every local benchmark. The
     * child job lets onPause cancel just this run, including its teardown. */
    internal suspend fun <T> withBenchmarkSession(block: suspend () -> T): T =
        withContext(Dispatchers.Main.immediate) {
            scope.ensureActive()
            check(!offlineBenchmarkBlocked)
            benchmarkJob = coroutineContext.job
            benchmarkRunning = true
            try {
                reconcileWarmup()
                val result = block()
                ensureActive()
                result
            } finally {
                benchmarkJob = null
                benchmarkRunning = false
                reconcileWarmup()
            }
        }

    suspend fun benchmarkOfflineModels(selection: BenchmarkSelection,
                                       update: (BenchmarkProgress) -> Unit): BenchmarkResult = withBenchmarkSession {
        check(selection.available(readyDevices, ::backendReady, ::textReady))
        val pcm = if (selection.speech != null) loadOfflineBenchmarkAudio(app) else null
        val speech = selection.speech?.let { engine(Speech(it, selection.speechDevice)) }
        val text = selection.text?.let { engine(Text(it, selection.textDevice)) }
        asrWarmup.withBenchmarkModel(recognizer, speech, OfflineRecognizer::unloadAndWait, useSpeech) {
            mtWarmup.withBenchmarkModel(translator, text, GgufTranslator::unloadAndWait, useText) {
                val result = runOfflineBenchmark(speech, text, selection.request, pcm, update)
                // Read the actual worker identities while temporary sessions are still bound.
                result.copy(
                    recognitionDevice = when (speech) {
                        is QnnRecognizer -> qnnDeviceSoc
                        is QwenRecognizer -> benchmarkDevice(speech.loadedDevice)
                        else -> null
                    },
                    translationDevice = text?.let { benchmarkDevice(it.loadedDevice) },
                )
            }
        }
    }

    private fun benchmarkDevice(name: String) = when (name) {
        "", "CPU" -> null
        "Hexagon" -> "Hexagon V" + HexagonKernels.architecture
        else -> name
    }

    private fun reconcileWarmup() {
        val session = captioning() && !suppressWarmup
        val foreground = (warmForeground || session) && !suppressWarmup
        val blocked = if (session) benchmarkRunning || removing != null || switching else offlineBenchmarkBlocked
        asrWarmup.reconcile(foreground, useSpeech && dictationReady, asrAutoWarm || session, blocked)
        mtWarmup.reconcile(foreground, useText && translationModelReady, mtAutoWarm || session, blocked)
    }

    fun selectSpeechBackend(backend: SpeechBackend, device: GgufDevice = GgufDevice.CPU,
                            onSelected: () -> Unit = {}) = select(Speech(backend, device), mt, onSelected)

    fun selectTextModel(model: TextModel, device: GgufDevice = GgufDevice.CPU,
                        onSelected: () -> Unit = {}) = select(asr, Text(model, device), onSelected)

    fun selectPair(pair: ModelPair, onSelected: () -> Unit = {}): Boolean {
        if (!backendReady(pair.speech) || !textReady(pair.text)) return false
        return select(Speech(pair.speech, preferredDevice(pair.speech)), Text(pair.text, preferredDevice(pair.text)), onSelected)
    }

    /** Release the previous handles before trying a different backend. A failed or
     * cancelled trial never becomes the saved choice or changes a cloud route. */
    private fun select(speech: Speech, text: Text, onSelected: () -> Unit): Boolean {
        if (speech != asr && (!backendReady(speech.model) || speech.device !in readyDevices ||
                !speech.model.gguf && speech.device != GgufDevice.CPU) ||
            text != mt && (!textReady(text.model) || text.device !in readyDevices)) return false
        return applySelection(speech, text, onSelected)
    }

    private fun applySelection(speech: Speech, text: Text, onSelected: () -> Unit): Boolean {
        if (offlineBenchmarkBlocked) return false
        val changeAsr = speech != asr
        val changeMt = text != mt
        failedModel = ""
        if (!changeAsr && !changeMt) {
            onSelected()
            return true
        }
        val oldAsr = if (changeAsr) recognizer else null
        val oldMt = if (changeMt) translator else null
        val testSpeech = changeAsr && speech.device != GgufDevice.CPU
        val testText = changeMt && text.device != GgufDevice.CPU
        checkingModel = when {
            testSpeech -> speech.model.component
            testText -> text.model.component
            else -> ""
        }
        checkDevice = if (testSpeech) speech.device else text.device
        switching = true
        if (changeAsr) asrWarmup.clear()
        if (changeMt) mtWarmup.clear()
        fun commit() {
            if (changeAsr) {
                asr = speech
                asrWarmup = speechWarmup()
            }
            if (changeMt) {
                mt = text
                mtWarmup = textWarmup()
            }
            prefs.edit {
                putString("speechBackend", speech.model.name)
                putString("speechDevice", speech.device.name)
                putString("textModel", text.model.name)
                putString("textDevice", text.device.name)
            }
            onSelected()
        }
        val trial = testSpeech || testText
        // Non-accelerated changes are synchronous for controller snapshots.
        if (!trial) commit()
        switchJob = scope.launch(start = CoroutineStart.LAZY) {
            var accepted = false
            try {
                oldAsr?.unloadAndWait()
                oldMt?.unloadAndWait()
                if (testSpeech) AcceleratorCheck.speech(app, engine(speech))
                if (testText) AcceleratorCheck.text(engine(text))
                ensureActive()
                if (trial) {
                    check(!occupied() && !captioning())
                    commit()
                }
                accepted = true
            } catch (_: TimeoutCancellationException) {
                failedModel = checkingModel
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failedModel = checkingModel
            } finally {
                try {
                    if (!accepted && trial) withContext(NonCancellable) {
                        if (testSpeech) engine(speech).unloadAndWait()
                        if (testText) engine(text).unloadAndWait()
                    }
                } finally {
                    switchJob = null
                    cancellingCheck = false
                    checkingModel = ""
                    switching = false
                    reconcileWarmup()
                }
            }
        }
        switchJob?.start()
        return true
    }

    fun autoWarm(speech: Boolean) = if (speech) asrAutoWarm else mtAutoWarm
    fun warmState(speech: Boolean) = if (speech) recognizer.warmState else translator.warmState
    fun canWarm(speech: Boolean): Boolean {
        if (!warmForeground || offlineBenchmarkBlocked) return false
        val available = if (speech) useSpeech && dictationReady else useText && translationModelReady
        if (!available) return false
        return when (warmState(speech).value) {
            WarmState.COLD -> !autoWarm(speech)
            WarmState.FAILED -> true
            else -> false
        }
    }

    fun setAutoWarm(speech: Boolean, enabled: Boolean) {
        if (speech) asrAutoWarm = enabled else mtAutoWarm = enabled
        prefs.edit { putBoolean(if (speech) "asrAutoWarm" else "mtAutoWarm", enabled) }
        suppressWarmup = false
        reconcileWarmup()
    }

    fun warmManually(speech: Boolean): Boolean {
        if (!canWarm(speech)) return false
        suppressWarmup = false
        (if (speech) asrWarmup else mtWarmup).requestManual()
        reconcileWarmup()
        return true
    }

    suspend fun removeOfflineModel(id: String): Boolean {
        val selectedText = id == mt.model.component
        if (offlineBenchmarkBlocked || selectedText && translating() && useText || !components[id].removable) return false
        if (SpeechBackend.entries.none { it.component == id } && TextModel.entries.none { it.component == id }) return false
        removing = id
        try {
            if (id == speechBackend.component) asrWarmup.clear()
            if (selectedText) mtWarmup.clear()
            speechEngines.filterKeys { it.model.component == id }.values.forEach { it.unloadAndWait() }
            textEngines.filterKeys { it.model.component == id }.values.forEach { it.unloadAndWait() }
            return !occupied() && !captioning() && (!selectedText || !translating() || !useText) && components.remove(id)
        } finally {
            removing = null
            reconcileWarmup()
        }
    }
}
