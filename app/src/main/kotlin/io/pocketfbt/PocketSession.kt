package io.pocketfbt

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.pocketfbt.translation.*
import io.pocketfbt.pose.PoseModels
import io.pocketfbt.solve.PoseSolver.Smoothing
import kotlinx.coroutines.*
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicLong

/** One main-thread session shared by the phone, notification and local Wi-Fi controller. */
internal class PocketSession private constructor(private val app: Application, val name: String) {
    companion object {
        private val voiceTickets = AtomicLong()
        var current: PocketSession? = null
            private set
        @JvmStatic fun get(context: Context, name: String): PocketSession {
            current?.let {
                if (it.name == name) return it
                it.stopAll()
                it.discovery.stop()
                it.scope.cancel()
            }
            return PocketSession(context.applicationContext as Application, name).also { current = it }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
    val ui = TrackingState().apply {
        height = prefs.getString("height", "").orEmpty()
        model = PoseModels.values().find { it.name == prefs.getString("model", "") } ?: PoseModels.FULL
        points = prefs.getString("trackingPoints", "5")?.toIntOrNull()?.takeIf { it in listOf(3, 5, 6) } ?: 5
        profile = Smoothing.values().find { it.name == prefs.getString("smoothing", "") } ?: Smoothing.STABLE
    }
    val profiles = app.resources.getStringArray(R.array.profiles).toList()
    val trackers = app.resources.getStringArray(R.array.tracker_names).toList()
    val components = ComponentLibrary.get(app)
    val models = ModelLibrary(components)
    val osc = OscSettings(prefs)
    val discovery = OscDiscovery(app, scope, ::applyDiscoveredTarget)
    val phrases = PhraseStore(prefs)
    val micProbe = MicProbe(app)
    val monitor = QuestMonitor(app, prefs, scope, ::connectionChanged)
    private val repository = AppComponents.get(app)
    private val translator = HyTranslator(repository, scope)
    private val cpuRecognizer = QwenRecognizer(repository, scope)
    private val qnnRecognizer = QnnRecognizer(app, repository, scope)
    private val cpuWarmup = Warmup(scope, cpuRecognizer::retainWarm, cpuRecognizer::warm)
    private val qnnWarmup = Warmup(scope, qnnRecognizer::retainWarm, qnnRecognizer::warm)
    var speechBackend by mutableStateOf(SpeechBackend.entries.firstOrNull {
        prefs.getString("speechBackend", null) == it.name && backendSupported(it)
    } ?: SpeechBackend.CPU)
        private set
    private val recognizer get() = recognizer(speechBackend)
    private val mtWarmup = Warmup(scope, translator::retainWarm, translator::warm)
    private var warmForeground by mutableStateOf(false)
    private var asrAutoWarm by mutableStateOf(prefs.getBoolean("asrAutoWarm", false))
    private var mtAutoWarm by mutableStateOf(prefs.getBoolean("mtAutoWarm", false))
    private var suppressWarmup by mutableStateOf(false)
    var benchmarkRunning by mutableStateOf(false)
        private set
    private var switchingSpeechBackend by mutableStateOf(false)
    private var benchmarkJob: Job? = null
    val chat = ChatSession(prefs, scope, monitor, osc, translator = translator,
        installed = { components[MT_COMPONENT].ready }, allowed = { lanGranted },
        inferenceReserved = { benchmarkRunning }, voiceActive = { voice != null }, dictationActive = { dictation?.busy == true },
        manualPriority = { captionDelivery?.yieldToManual(it) }, changed = ::updateService)
    var webInfo by mutableStateOf("")
        private set
    var peer by mutableStateOf("")
        private set
    var serviceError by mutableStateOf("")
    var voice by mutableStateOf<VoiceTranslation?>(null)
        private set
    var lastVoiceCaption by mutableStateOf("")
        private set
    private var captionDelivery: VoiceCaptionDelivery? = null
    var dictation by mutableStateOf<VoiceDictation?>(null)
        private set
    var voiceNotice by mutableStateOf("")
        private set
    var voiceTicket = 0L
        private set
    private var startVoiceCapture: (() -> Unit)? = null
    private var voiceStartup: Job? = null
    private var activity = WeakReference<MainActivity>(null)
    val screen get() = activity.get()
    private val foregroundVoiceObserver = LifecycleEventObserver { owner, event ->
        if (screen === owner && event == Lifecycle.Event.ON_PAUSE) {
            benchmarkJob?.cancel()
            cancelDictation()
        }
    }
    val remote = RemotePanel(app, ::onWebChanged, ::request)
    val ongoing get() = monitor.running || remote.enabled() || chat.publishing
    private var lastStatus = 0
    private var stopping = false

    init {
        scope.launch {
            snapshotFlow { targetLocked }.collect { if (!it) applyDiscoveredTarget() }
        }
        scope.launch {
            snapshotFlow { listOf(warmForeground, asrAutoWarm, mtAutoWarm, speechBackend, dictationReady, translationModelReady,
                modelWorkActive, suppressWarmup) }.collect { reconcileWarmup() }
        }
    }

    fun attach(owner: MainActivity) {
        screen?.lifecycle?.removeObserver(foregroundVoiceObserver)
        activity = WeakReference(owner)
        owner.lifecycle.addObserver(foregroundVoiceObserver)
        suppressWarmup = false
        warmForeground = true
        refreshDiscovery()
    }

    fun detach(owner: MainActivity) {
        owner.lifecycle.removeObserver(foregroundVoiceObserver)
        if (screen === owner) {
            warmForeground = false
            reconcileWarmup()
            cancelDictation()
            if (!chat.liveWeb) chat.setLive(false)
            if (voice == null) micProbe.stop()
            activity.clear()
        }
        refreshDiscovery()
        monitor.save()
        saveTracking()
    }

    val targetLocked get() = ui.active || chat.locked || chat.live || micProbe.running || voice != null || dictation?.busy == true
    val targetLockHint get() = when {
        voice != null -> "请先停止语音翻译，再修改目标。"
        dictation?.busy == true -> "请结束语音输入，再修改目标。"
        micProbe.running -> "请先在手机上停止检查开麦，再修改目标。"
        chat.live -> "请先关闭实时显示，再修改目标。"
        chat.sending -> "请先结束当前发送，再修改目标。"
        else -> "请先停止追踪和广播，再修改目标。"
    }
    val lanGranted get() = Build.VERSION.SDK_INT < 37 ||
        app.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    fun refreshDiscovery() {
        if (!lanGranted) {
            stopVoice("已失去局域网权限，录音已停止。")
            micProbe.stop()
            chat.setLive(false)
        }
        if (lanGranted && (screen != null || remote.enabled() || voice != null)) discovery.start() else discovery.stop()
    }

    private fun recognizer(backend: SpeechBackend): OfflineRecognizer = when (backend) {
        SpeechBackend.CPU -> cpuRecognizer
        SpeechBackend.QNN -> qnnRecognizer
    }

    fun backendSupported(backend: SpeechBackend) = when (backend) {
        SpeechBackend.CPU -> CpuNative.available
        SpeechBackend.QNN -> components.catalog[ASR_QNN_COMPONENT].incompatibility.isEmpty()
    }
    fun backendReady(backend: SpeechBackend) = backendSupported(backend) && components[backend.component].ready
    val dictationReady get() = !switchingSpeechBackend && backendReady(speechBackend)
    val speechReady get() = dictationReady && translationModelReady
    val translationModelReady get() = CpuNative.available && components[MT_COMPONENT].ready
    val offlineBenchmarkBlocked get() = benchmarkRunning || switchingSpeechBackend || voice != null || dictation?.busy == true ||
        chat.live || chat.locked || chat.composing || ui.active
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
            if (request.speech) speech.unloadAndWait()
            if (request.translation) translator.unloadAndWait()
            return runOfflineBenchmark(speech, translator, request, pcm, update)
        } finally {
            benchmarkJob = null
            benchmarkRunning = false
            reconcileWarmup()
        }
    }

    private fun reconcileWarmup() {
        val foreground = warmForeground && !suppressWarmup
        cpuWarmup.reconcile(foreground, speechBackend == SpeechBackend.CPU && dictationReady, asrAutoWarm, modelWorkActive)
        qnnWarmup.reconcile(foreground, speechBackend == SpeechBackend.QNN && dictationReady, asrAutoWarm, modelWorkActive)
        mtWarmup.reconcile(foreground, translationModelReady, mtAutoWarm, modelWorkActive)
    }

    fun selectSpeechBackend(backend: SpeechBackend): Boolean {
        if (backend == speechBackend) return true
        if (modelWorkActive || !backendReady(backend)) return false
        val previous = speechBackend
        val previousModel = recognizer
        switchingSpeechBackend = true
        speechBackend = backend
        prefs.edit { putString("speechBackend", backend.name) }
        (if (previous == SpeechBackend.CPU) cpuWarmup else qnnWarmup).clear()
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
        if (autoWarm(speech) || !canWarm(speech)) return
        suppressWarmup = false
        (if (!speech) mtWarmup else if (speechBackend == SpeechBackend.CPU) cpuWarmup else qnnWarmup).requestManual()
        reconcileWarmup()
    }

    suspend fun removeOfflineModel(id: String): Boolean {
        if (modelWorkActive || id == MT_COMPONENT && chat.translate) return false
        when (id) {
            ASR_COMPONENT -> {
                cpuWarmup.clear()
                cpuRecognizer.unloadAndWait()
            }
            ASR_QNN_COMPONENT -> {
                qnnWarmup.clear()
                qnnRecognizer.unloadAndWait()
            }
            MT_COMPONENT -> {
                mtWarmup.clear()
                translator.unloadAndWait()
            }
            else -> return false
        }
        return (!modelWorkActive && (id != MT_COMPONENT || !chat.translate) && components.remove(id))
            .also { if (!it) reconcileWarmup() }
    }

    @JvmOverloads fun startDictation(live: Boolean = false): Boolean {
        val activity = screen ?: return false
        if (benchmarkRunning || voice != null || dictation?.busy == true || ui.page != Page.TEXT ||
            chat.input.telemetry || chat.locked || chat.composing || chat.live || !dictationReady ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !activity.hasWindowFocus() ||
            app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        dictation?.cancel()
        dictation = VoiceDictation(AndroidAudioSource(timestamped = false), recognizer, live = live)
            .also { it.start(scope) }
        return true
    }

    fun finishDictation() { dictation?.finish() }

    fun cancelDictation() {
        dictation?.cancel()
        dictation = null
    }

    fun startVoice(expectedTarget: OscTarget, choices: TranslationOptions) {
        val activity = screen ?: return
        if (voice != null || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (benchmarkRunning || dictation?.busy == true || chat.locked || chat.live || osc.target != expectedTarget) {
            voiceNotice = "请结束当前发送、实时显示或测速，并确认 VRChat 目标后重试。"
            return
        }
        val address = expectedTarget.endpoint ?: return
        val peer = address.address as? Inet4Address ?: return
        if (!speechReady || !lanGranted || app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voiceNotice = "无法开始录音，请检查录音和局域网权限，并安装两个离线模型。"
            return
        }
        val detected = discovery.devices.singleOrNull { it.target == expectedTarget }
        val ticket = voiceTickets.incrementAndGet()
        val run = VoiceTranslation(scope, AndroidAudioSource(), recognizer, translator, choices,
            onCaption = { generation, block, pages ->
                if (voiceTicket == ticket && !chat.locked) captionDelivery?.offer(generation, block, pages)
            }, onCaptionInvalidated = { generation ->
                if (voiceTicket == ticket) {
                    lastVoiceCaption = ""
                    captionDelivery?.invalidate(generation)
                }
            }) {
            if (voiceTicket == ticket) stopVoice(it)
        }
        captionDelivery = VoiceCaptionDelivery(scope, emit = { generation, page, isLatest ->
            if (voiceTicket != ticket) false else {
                val network = micProbe.network
                check(network != null || peer.isLoopbackAddress)
                chat.sendVoice(address, page, { socket -> network?.bindSocket(socket) }) { send ->
                    isLatest() && micProbe.checkBeforeSend() && run.sendIfCurrent(generation, isLatest, send)
                }
            }
        }, onSent = { lastVoiceCaption = it }, onFailure = {
            if (voiceTicket == ticket) stopVoice("发往 VRChat 的 OSC 消息失败，已停止翻译。请检查连接后重试。")
        }, awaitWire = chat::awaitChatReadingWindow)
        voiceNotice = "正在启动麦克风服务…"
        voiceTicket = ticket
        voice = run
        startVoiceCapture = {
            run.start()
            micProbe.start(peer, detected, run::signal, queryScope = scope, targetPort = expectedTarget.port,
                onVerified = run::verifiedSignal) { if (voiceTicket == ticket) stopVoice(it) }
            if (voiceTicket == ticket) {
                if (micProbe.running) voiceNotice = "" else stopVoice("无法启动游戏开麦监听。")
            }
        }
        try {
            app.startForegroundService(Intent(app, VoiceTranslationService::class.java).putExtra(VoiceTranslationService.TICKET, ticket))
            voiceStartup = scope.launch {
                delay(4_000)
                if (voiceTicket == ticket && startVoiceCapture != null) stopVoice("麦克风服务未能启动。")
            }
        } catch (_: RuntimeException) { stopVoice("无法启动麦克风服务，请在手机前台重新开启。") }
    }

    fun voiceForeground(ticket: Long) {
        if (voiceTicket != ticket) return
        val start = startVoiceCapture ?: return
        startVoiceCapture = null
        voiceStartup?.cancel()
        voiceStartup = null
        start()
    }

    fun stopVoice(reason: String = "", stopService: Boolean = true) {
        val active = voice ?: return
        voiceTicket = 0L
        captionDelivery?.stop()
        captionDelivery = null
        lastVoiceCaption = ""
        active.stop()
        voice = null
        voiceNotice = reason
        startVoiceCapture = null
        voiceStartup?.cancel()
        voiceStartup = null
        micProbe.stop()
        if (stopService) app.stopService(Intent(app, VoiceTranslationService::class.java))
        if (screen == null && !remote.enabled()) discovery.stop()
    }

    private fun applyDiscoveredTarget() {
        micProbe.checkSource(discovery.devices)
        if (targetLocked || !osc.automatic || discovery.searching) return
        osc.applyDiscovery(osc.preferred(discovery.devices))
    }

    fun selectTarget(device: OscDevice): Boolean {
        if (targetLocked || device !in discovery.devices) return false
        osc.select(device)
        chat.stop()
        return true
    }

    fun useAutomaticTarget(): Boolean {
        if (targetLocked) return false
        osc.enableDiscovery()
        refreshDiscovery()
        applyDiscoveredTarget()
        return true
    }

    fun saveTracking() = prefs.edit {
        putString("height", ui.height)
        putString("trackingPoints", ui.points.toString())
        putString("model", ui.model.name)
        putString("smoothing", ui.profile.name)
    }

    fun setTarget(target: OscTarget): Boolean {
        if (targetLocked) return false
        osc.save(target)
        chat.stop()
        return true
    }

    private fun connectionChanged() {
        if (!monitor.running || monitor.retry > 0) chat.telemetryDisconnected()
        updateService()
    }

    private fun onWebChanged(message: String) {
        webInfo = message
        if (!remote.enabled()) {
            peer = ""
            if (chat.liveWeb) chat.setLive(false)
        }
        refreshDiscovery()
        updateService()
    }

    private fun request(client: String, request: JSONObject): JSONObject {
        // ControlServer only dispatches requests from the first browser's IP.
        peer = client
        return webRequest(request)
    }

    private fun updateService() {
        if (stopping) return
        val state = (if (monitor.running) 1 else 0) + (if (remote.enabled()) 2 else 0) +
            (if (chat.publishing) 4 else 0) + (monitor.retry shl 3)
        if (state == lastStatus) return
        lastStatus = state
        val intent = Intent(app, SessionService::class.java)
        if (state == 0) app.stopService(intent)
        else try {
            serviceError = ""
            app.startForegroundService(intent)
        } catch (_: RuntimeException) { serviceFailed() }
    }

    fun serviceFailed() {
        stopAll()
        serviceError = "无法启动后台服务，请在手机前台重新开启。"
    }

    fun stopAll() {
        stopping = true
        benchmarkJob?.cancel()
        suppressWarmup = true
        cpuWarmup.clear()
        qnnWarmup.clear()
        mtWarmup.clear()
        cancelDictation()
        stopVoice()
        micProbe.stop()
        components.pauseAll()
        chat.stop()
        cpuRecognizer.unload()
        qnnRecognizer.unload()
        translator.unload()
        monitor.stop()
        remote.close()
        screen?.closeCamera()
        stopping = false
        updateService()
    }
}
