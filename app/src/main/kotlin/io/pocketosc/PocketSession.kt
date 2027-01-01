package io.pocketosc

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.*
import io.pocketosc.core.TrackerSelection
import io.pocketosc.pose.FaceDevice
import io.pocketosc.pose.FaceDevices
import io.pocketosc.pose.GLR_MODEL
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.pocketosc.chat.ChatSession
import io.pocketosc.chat.TranslationPath
import io.pocketosc.chat.PhraseStore
import io.pocketosc.components.ComponentLibrary
import io.pocketosc.components.ModelLibrary
import io.pocketosc.extensions.ExtensionHost
import io.pocketosc.extensions.ExtensionRouting
import io.pocketosc.extensions.ExtensionTask
import io.pocketosc.extensions.SharedPreferencesExtensionRouteStore
import io.pocketosc.i18n.LocalePreferences
import io.pocketosc.network.CaptionRoute
import io.pocketosc.network.bindLan
import io.pocketosc.network.faceQueryDevice
import io.pocketosc.network.queryAvatarFace
import io.pocketosc.network.selectLink
import io.pocketosc.network.OscDevice
import io.pocketosc.network.OscDiscovery
import io.pocketosc.network.OscSettings
import io.pocketosc.network.OscTarget
import io.pocketosc.online.ModelRouting
import io.pocketosc.online.OnlineChime
import io.pocketosc.online.OnlineModels
import io.pocketosc.online.ModelRoute
import io.pocketosc.online.OnlineRetry
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.benchmarkPose
import io.pocketosc.quest.QuestMonitor
import io.pocketosc.heart.BluetoothHeartRadio
import io.pocketosc.heart.HeartMonitor
import io.pocketosc.service.SessionService
import io.pocketosc.service.VoiceTranslationService
import io.pocketosc.sharing.*
import io.pocketosc.solve.PoseSolver.Smoothing
import io.pocketosc.translation.*
import io.pocketosc.ui.settings.SettingsNotices
import io.pocketosc.ui.settings.UPDATE_NOTICE
import io.pocketosc.ui.settings.EXTENSION_UPDATE_NOTICE
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import io.pocketosc.updates.ReleaseWatcher
import io.pocketosc.web.BrowserAudio
import io.pocketosc.web.WebMicrophone
import io.pocketosc.web.RemotePanel
import io.pocketosc.web.WebQuest
import io.pocketosc.web.WebServices
import io.pocketosc.web.webEstimate
import io.pocketosc.web.webRequest
import java.lang.ref.WeakReference
import java.net.Inet4Address
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.future.future
import org.json.JSONObject

/** One main-thread session shared by the phone, notification and local Wi-Fi controller. */
internal class PocketSession internal constructor(
    private val app: Application,
    val name: String,
    private val accounts: OnlineModels = OnlineModels(app),
    heartRadio: io.pocketosc.heart.HeartRadio = BluetoothHeartRadio(app),
) {
    companion object {
        private val voiceTickets = AtomicLong()
        var current: PocketSession? = null
            private set
        @JvmStatic fun get(context: Context, name: String) = getOrCreate(name) {
            PocketSession(context.applicationContext as Application, name)
        }

        internal fun getOrCreate(name: String, factory: () -> PocketSession): PocketSession {
            current?.let {
                if (it.name == name) return it
                it.close()
            }
            return factory().also { check(it.name == name); current = it }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val webServices = WebServices(this, scope)
    val webMicrophone = WebMicrophone(this, scope)
    private val onlineChime = OnlineChime(scope)
    private var chatRetry = OnlineRetry(onlineChime::play)
    private val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
    val backgroundSettingsPromptSeen get() = prefs.getBoolean("backgroundSettingsPromptSeen", false)
    fun markBackgroundSettingsPromptSeen() = prefs.edit {
        putBoolean("backgroundSettingsPromptSeen", true)
    }
    val settingsNotices = SettingsNotices()
    val releaseWatcher = ReleaseWatcher(scope, { LocalePreferences.language(app) }) {
        settingsNotices.set(UPDATE_NOTICE, it)
    }
    val components = ComponentLibrary.get(app)
    val models = ModelLibrary(components)
    val ui = TrackingState().apply {
        height = prefs.getString("height", "").orEmpty()
        faceMode = prefs.getBoolean("faceMode", false)
        enhancedFace = prefs.getBoolean("enhancedFace", false)
        faceDevices = FaceDevices.restore(prefs.getString("holisticDevice", null),
            prefs.getString("glrDevice", null), models.glrNpu)
        faceHands = prefs.getBoolean("faceHands", true)
        faceUpper = prefs.getBoolean("faceUpper", true)
        nativeFace = prefs.getBoolean("nativeFace", true)
        expressions = prefs.getBoolean("faceExpressions", false)
        model = PoseModels.values().find { it.name == prefs.getString("model", "") } ?: PoseModels.FULL
        val savedMask = prefs.getInt("trackerMask", 0).takeIf { it in 1..TrackerSelection.ALL }
        points = prefs.getString("trackingPoints", "5")?.toIntOrNull()?.takeIf {
            it in listOf(1, 3, 5, 6) || (it == 0 && savedMask != null)
        } ?: 5
        customMask = savedMask ?: TrackerSelection.preset(points).mask()
        profile = Smoothing.values().find { it.name == prefs.getString("smoothing", "") } ?: Smoothing.STABLE
    }
    var appearance by mutableStateOf(prefs.getString("appearance", "system").orEmpty())
        private set
    var reduceGlass by mutableStateOf(prefs.getBoolean("reduceGlass", false))
        private set
    fun setAppearance(mode: String = appearance, reduce: Boolean = reduceGlass) {
        require(mode in listOf("system", "light", "dark"))
        appearance = mode
        reduceGlass = reduce
        prefs.edit { putString("appearance", mode); putBoolean("reduceGlass", reduce) }
    }

    val profiles get() = LocalePreferences.localized(app).resources.getStringArray(R.array.profiles).toList()
    val trackers get() = LocalePreferences.localized(app).resources.getStringArray(R.array.tracker_names).toList()
    internal fun webResources(language: String) = LocalePreferences.forLanguage(app, language).resources
    /** External engines are registered and routed independently from official models. */
    val extensionHost: ExtensionHost = ExtensionHost(app, prefs, scope,
        { extensionRoutes.removed(it) }, ::updateService, ::lostExtension) { lanGranted }
    val extensions get() = extensionHost.registry
    val extensionPackages get() = extensionHost.packages
    val extensionSharing get() = extensionHost.sharing
    val extensionIndexes get() = extensionHost.indexes
    val lanExtensionDiscovery get() = extensionHost.discovery
    val extensionRoutes = ExtensionRouting(SharedPreferencesExtensionRouteStore(prefs), extensions,
        busy = { !routes.editable || sharing.active || extensionPackages.busy },
        changed = ::routesChanged)
    val osc = OscSettings(prefs)
    val discovery = OscDiscovery(app, scope, ::applyDiscoveredTarget)
    val phrases = PhraseStore(prefs)
    private val captionRoute = CaptionRoute(app) { stopVoice(it) }
    val heart: HeartMonitor = HeartMonitor(heartRadio, scope) {
        chat.heartDisconnected()
        updateService()
    }
    val monitor = QuestMonitor(app, prefs, scope, ::connectionChanged)
    val sharing = ModelSharing(app, scope, { lanGranted }, ::updateService, ::lostModels, name)
    val offline = OfflineModels(app, prefs, components, scope,
        occupied = ::modelsOccupied, captioning = { voice != null || sharing.hosting != null },
        translating = { chat.translate })
    private fun modelsOccupied() = dictationBusy || chat.live || chat.locked || chat.composing || ui.active
    val routes: ModelRouting = ModelRouting(accounts, { offlineBenchmarkBlocked }, extensionRoutes) { _, _ ->
        routesChanged()
    }

    private fun routesChanged() {
        webServices.routesChanged()
        chatRetry = OnlineRetry(onlineChime::play)
        offline.localTasks(routes.local(true), routes.local(false))
        if (!extensionSharing.active) extensionPackages.cancelPreparation(unless = extensionRoutes.speech.extensionId)
        refreshExtensionDiscovery()
    }

    /** Explicit selection can load a local recognizer. Restoring preferences never does. */
    fun selectExtension(task: ExtensionTask, id: String): Boolean {
        if (!extensionRoutes.select(task, id)) return false
        if (task == ExtensionTask.SPEECH) prepareExtensionSpeech()
        return true
    }

    private fun prepareExtensionSpeech() {
        val id = extensionRoutes.speech.extensionId ?: return
        if (!extensionSharing.active || extensionSharing.hosting == id) extensionPackages.prepareSpeech(id)
    }

    private fun refreshExtensionDiscovery() {
        extensionHost.refresh(extensionRoutes, !stopping && (screen != null || voice != null || remote.enabled()))
    }

    private fun ready(speech: Boolean): Boolean = !offline.switching && when (val route = routes.current(speech)) {
        ModelRoute.Local -> if (speech) offline.dictationReady else offline.translationModelReady
        is ModelRoute.Cloud -> true
        is ModelRoute.Shared -> lanGranted && sharing.client?.peer === route.peer
        is ModelRoute.Extension -> extensionHost.ready(route.id, if (speech) ExtensionTask.SPEECH else ExtensionTask.TRANSLATION)
    }

    private fun clientFor(route: ModelRoute.Shared) =
        sharing.client?.takeIf { lanGranted && it.peer === route.peer } ?: throw SharedModelFailure()

    private fun currentRecognizer(): Recognizer = when (val route = routes.current(true)) {
        ModelRoute.Local -> offline.recognizer
        is ModelRoute.Cloud -> accounts.recognizer(route.profile)
        is ModelRoute.Shared -> clientFor(route)
        is ModelRoute.Extension -> ExtensionRecognizerAdapter(extensionHost.engine(route.id, ExtensionTask.SPEECH))
    }

    private fun currentTranslator(route: ModelRoute = routes.current(false)): Translator = when (route) {
        ModelRoute.Local -> offline.translator
        is ModelRoute.Cloud -> accounts.translator(route.profile)
        is ModelRoute.Shared -> clientFor(route)
        is ModelRoute.Extension -> ExtensionTranslatorAdapter(extensionHost.engine(route.id, ExtensionTask.TRANSLATION))
    }

    val dictationReady get() = ready(true)
    val translationModelReady get() = ready(false)
    val speechReady get() = dictationReady && translationModelReady
    val shareable: ModelOffer? get() {
        val speech = if (routes.local(true) && offline.dictationReady) {
            if (speechBackend == SpeechBackend.SENSE_VOICE) offline.speechLabel else "Qwen3-ASR · " + offline.speechLabel
        } else ""
        val text = if (routes.local(false) && offline.translationModelReady) offline.textLabel else ""
        return if (speech.isEmpty() && text.isEmpty()) null else ModelOffer(speech, text)
    }

    fun shareModels(shown: ModelOffer): Boolean {
        if (!lanGranted || !routes.editable || routes.shared || sharing.active || shareable != shown) return false
        sharing.host(SharedEngines(shown, if (shown.available(true)) offline.recognizer else null,
            if (shown.available(false)) offline.translator else null))
        return sharing.hosting != null
    }

    fun useSharedModels(peer: ModelPeer, speech: Boolean, text: Boolean) =
        lanGranted && sharing.client?.peer === peer && routes.selectPeer(peer, speech, text)

    private fun lostModels(peer: ModelPeer) =
        stopModelTasks(routes.peer(true) === peer, routes.peer(false) === peer, SHARED_LOST)

    private fun lostExtension(id: String) =
        stopModelTasks(routes.extension(true)?.id == id, routes.extension(false)?.id == id, EXTENSION_FAILED)

    private fun stopModelTasks(speech: Boolean, text: Boolean, reason: String) {
        if (speech || text) stopVoice(reason)
        if (speech && dictationBusy) {
            if (webMicrophone.dictating) webMicrophone.stop()
            cancelDictation()
        }
        if (text && chat.translate) chat.stop()
    }
    val speechBackend get() = offline.speechBackend
    /** The optional NPU extension is selected independently of a model's required files. */
    fun npuRuntimeInUse(id: String) = when (id) {
        "qnn" -> ui.faceDevices.glr == FaceDevice.NPU && models.glr.installed
        else -> id == offline.npuDownloadId && (offline.npuSelected || offline.switching || benchmarkRunning)
    }

    fun selectFaceDevice(model: String, device: FaceDevice): Boolean {
        if (ui.active || benchmarkRunning || ui.neutral == io.pocketosc.solve.FaceCalibration.State.SAMPLING) return false
        val selected = ui.faceDevices.select(model, device, models.glrNpuReady) ?: return false
        if (selected == ui.faceDevices) return true
        ui.faceDevices = selected
        saveTracking()
        if (ui.faceMode && (model != GLR_MODEL || ui.enhancedFace)) screen?.reloadFaceDevice()
        return true
    }
    /** Install only the selected recognizer and translator, skipping already verified files. */
    fun captionPack(pair: ModelPair? = null): List<String> {
        val ids = pair?.ids ?: buildList {
            if (routes.local(true)) add(speechBackend.component)
            if (routes.local(false)) add(offline.textModel.component)
        }
        if (ids.any { !components[it].ready && !components[it].canDownload }) return emptyList()
        return ids.filter { components[it].canDownload }
    }
    val benchmarkRunning get() = offline.benchmarkRunning
    val offlineBenchmarkBlocked get() = offline.offlineBenchmarkBlocked
    suspend fun benchmarkTracking(model: PoseModels, image: Uri, progress: (Int) -> Unit) =
        offline.withBenchmarkSession {
            check(!ui.cameraOpen && !ui.active && models.ready(model))
            benchmarkPose(app, model, image, progress)
        }
    suspend fun benchmarkTracking(model: PoseModels, jpeg: ByteArray, progress: (Int) -> Unit) =
        offline.withBenchmarkSession {
            check(!ui.cameraOpen && !ui.active && models.ready(model))
            benchmarkPose(app, model, jpeg, progress)
        }
    fun backendReady(backend: SpeechBackend) = offline.backendReady(backend)
    fun backendSupported(backend: SpeechBackend) = offline.backendSupported(backend)
    fun selectSpeechBackend(backend: SpeechBackend) = routes.local(true) && offline.selectSpeechBackend(backend)
    fun useLocalModel(speech: SpeechBackend?, text: TextModel?, device: GgufDevice): Boolean {
        if (!routes.editable || (speech == null) == (text == null)) return false
        return if (speech != null) offline.backendReady(speech) &&
            offline.selectSpeechBackend(speech, device) { routes.returnToLocal(true) }
        else text != null && offline.textReady(text) &&
            offline.selectTextModel(text, device) { routes.returnToLocal(false) }
    }

    val chat: ChatSession = ChatSession(prefs, scope, monitor, osc,
        heartRate = { heart.bpm },
        translator = Translator { source, target ->
            val route = routes.current(false)
            val adapter = currentTranslator(route)
            if (route is ModelRoute.Cloud) chatRetry.run {
                if (routes.current(false) != route) throw CancellationException("Online route changed")
                adapter.translate(source, target)
            } else adapter.translate(source, target)
        },
        installed = { translationModelReady }, allowed = { lanGranted },
        translationPath = {
            when (routes.current(false)) {
                ModelRoute.Local -> TranslationPath.LOCAL
                is ModelRoute.Cloud -> TranslationPath.CLOUD
                is ModelRoute.Shared -> TranslationPath.LAN
                is ModelRoute.Extension -> TranslationPath.EXTENSION
            }
        },
        inferenceReserved = { benchmarkRunning || offline.switching }, voiceActive = { voice != null }, dictationActive = { dictationBusy },
        manualPriority = { holdMs ->
            voice?.manualPriority()
            captionDelivery?.yieldToManual(holdMs)
        }, changed = ::updateService)
    var webInfo by mutableStateOf("")
        private set
    var peer by mutableStateOf("")
        private set
    // One explicit phone grant per web session. It is never persisted.
    private var modelGrant by mutableStateOf(false)
    var webModelControl: Boolean
        get() = modelGrant
        set(value) {
            if (modelGrant == value) return
            modelGrant = value
            webServices.modelGrantChanged()
        }
    var followGameMic by mutableStateOf(prefs.getBoolean("followGameMic", false))
        private set

    fun followGameMic(enabled: Boolean) {
        if (voice != null) return
        followGameMic = enabled
        prefs.edit { putBoolean("followGameMic", enabled) }
    }

    var captionOptions by mutableStateOf(TranslationOptions(
        prefs.getString("translationTargets", null).orEmpty().split(',')
            .filter { it in mtLanguages }.distinct().ifEmpty { listOf("en") },
        prefs.getBoolean("translationOriginal", false),
        prefs.getBoolean("translationLabels", false)
    ))
        private set

    fun updateCaptionOptions(shown: TranslationOptions, next: TranslationOptions): Boolean =
        captionOptions.applyEdit(shown, next)?.let(::setCaptionOptions) ?: false

    fun setCaptionOptions(options: TranslationOptions): Boolean {
        if (voice != null || options.targets.any { it !in mtLanguages }) return false
        captionOptions = options
        prefs.edit {
            putString("translationTargets", options.targets.joinToString(","))
            putBoolean("translationOriginal", options.showOriginal)
            putBoolean("translationLabels", options.labels)
        }
        return true
    }
    var serviceError by mutableStateOf("")
    var voice by mutableStateOf<VoiceTranslation?>(null)
        private set
    var lastVoiceCaption by mutableStateOf("")
        private set
    private var captionDelivery: VoiceCaptionDelivery? = null
    var dictation by mutableStateOf<VoiceDictation?>(null)
        private set
    val dictationBusy get() = dictation?.busy == true || webMicrophone.dictating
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
            offline.cancelBenchmark()
            cancelDictation()
        }
    }
    val webQuest = WebQuest(app, scope, monitor)
    val remote = RemotePanel(app, ::onWebChanged, ::request, webMicrophone)
    val ongoing get() = heart.running || monitor.running || remote.enabled() || chat.publishing || sharing.active || extensionSharing.active
    private var lastStatus = 0
    private var stopping = false

    private fun faceDevice(): OscDevice? {
        if (!ui.active || !ui.faceMode || !ui.nativeFace) return null
        return faceQueryDevice(discovery.devices, osc.target)
    }

    private suspend fun avatarSupport(device: OscDevice): Boolean? = withContext(Dispatchers.IO) {
        val peer = device.target.endpoint?.address as? Inet4Address ?: return@withContext null
        val port = device.queryPort ?: return@withContext null
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val link = manager.selectLink(peer, device.network) ?: return@withContext null
        queryAvatarFace(peer, port) { socket ->
            manager.bindLan(link.network, peer, link) { it.bindSocket(socket) }
        }
    }

    init {
        // Query only a discovered VRChat game while the user is sending native face tracking.
        // Its read-only support flag can change with the avatar. Never infer support from UDP.
        scope.launch {
            snapshotFlow { faceDevice() }.collectLatest { device ->
                ui.avatarFace = null
                if (device == null) return@collectLatest
                while (isActive && faceDevice() == device) {
                    val supported = avatarSupport(device)
                    if (faceDevice() != device) break
                    ui.avatarFace = supported
                    delay(if (supported == null) 10_000L else 5_000L)
                }
            }
        }
        scope.launch {
            snapshotFlow { targetLocked }.collect { if (!it) applyDiscoveredTarget() }
        }
        scope.launch {
            snapshotFlow { extensions.packages }.combine(extensionIndexes.changes) { packages, _ -> packages }
                .collectLatest { records ->
                    settingsNotices.set(EXTENSION_UPDATE_NOTICE, extensionIndexes.hasUpdate(records, BuildConfig.VERSION_NAME))
                }
        }
        extensionPackages.refresh()
        routesChanged()
        offline.observe()
    }

    fun attach(owner: MainActivity) {
        screen?.lifecycle?.removeObserver(foregroundVoiceObserver)
        activity = WeakReference(owner)
        owner.lifecycle.addObserver(foregroundVoiceObserver)
        offline.foreground(true)
        refreshDiscovery()
    }

    fun detach(owner: MainActivity) {
        owner.lifecycle.removeObserver(foregroundVoiceObserver)
        if (screen === owner) {
            offline.foreground(false)
            heart.leavePage()
            cancelDictation()
            if (!chat.liveWeb) chat.setLive(false)
            activity.clear()
        }
        refreshDiscovery()
        monitor.save()
        saveTracking()
    }

    val targetLocked get() = ui.active || chat.locked || chat.live || voice != null || dictationBusy
    val targetLockHint get() = when {
        voice != null -> "请先停止语音翻译，再修改目标。"
        dictationBusy -> "请结束语音输入，再修改目标。"
        chat.live -> "请先关闭实时显示，再修改目标。"
        chat.sending -> "请先结束当前发送，再修改目标。"
        else -> "请先停止追踪和广播，再修改目标。"
    }
    val lanGranted get() = Build.VERSION.SDK_INT < 37 ||
        app.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    fun refreshDiscovery() {
        refreshExtensionDiscovery()
        if (!lanGranted) {
            if (sharing.active || sharing.discovery.running) sharing.stop(ShareProblem.NETWORK)
            webMicrophone.grant(false)
            stopVoice("已失去局域网权限，录音已停止。")
            chat.setLive(false)
        }
        if (lanGranted && (screen != null || remote.enabled() || voice != null)) discovery.start() else discovery.stop()
    }

    fun startDictation(feedback: (VoiceDictation.Cue) -> Unit,
                       source: AudioSource = AndroidAudioSource(timestamped = false)): Boolean {
        val activity = screen ?: return false
        if (benchmarkRunning || voice != null || dictationBusy || ui.page != Page.TEXT ||
            chat.blocksInput || chat.composing || chat.live || !dictationReady ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !activity.hasWindowFocus() ||
            app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        if (!chat.takeEditor(false)) return false
        dictation?.cancel()
        prepareExtensionSpeech()
        dictation = VoiceDictation(source, currentRecognizer(),
            live = routes.local(true),
            online = routes.cloud(true),
            onOnlineError = onlineChime::play, feedback = feedback)
            .also { it.start(scope) }
        return true
    }

    fun finishDictation() { dictation?.finish() }

    fun cancelDictation() {
        dictation?.cancel()
        dictation = null
    }

    fun startBrowserDictation(source: BrowserAudio): VoiceDictation {
        check(webMicrophone.allowed && webMicrophone.dictating && dictationReady)
        prepareExtensionSpeech()
        return VoiceDictation(source, currentRecognizer(), live = routes.local(true),
            online = routes.cloud(true), onOnlineError = onlineChime::play).also { it.start(scope) }
    }

    fun startBrowserCaptions(source: BrowserAudio): VoiceTranslation? {
        check(webMicrophone.captioning && webMicrophone.mayConfigureCaptions &&
            source.requiresOpenWindow == followGameMic && voice == null)
        createVoice(osc.target, captionOptions, source)
        return voice
    }

    fun startVoice(expectedTarget: OscTarget, choices: TranslationOptions, source: AudioSource? = null) {
        val activity = screen ?: return
        if (voice != null || ui.page != Page.CAPTIONS || choices != captionOptions ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voiceNotice = "无法开始录音，请检查录音和局域网权限，以及识别和翻译是否可用。"
            return
        }
        val pico = activity.deviceProfile == DeviceProfile.PICO
        createVoice(expectedTarget, choices, source ?: AndroidAudioSource(waitForInput = pico), pico)
    }

    private fun createVoice(expectedTarget: OscTarget, choices: TranslationOptions, source: AudioSource, pico: Boolean = false) {
        if (benchmarkRunning || dictationBusy || chat.locked || chat.live || osc.target != expectedTarget) {
            voiceNotice = "请结束当前发送、实时显示或测速，并确认 VRChat 目标后重试。"
            return
        }
        val address = expectedTarget.endpoint ?: return
        val peer = address.address as? Inet4Address ?: return
        if (!speechReady || !lanGranted) {
            voiceNotice = "无法开始录音，请检查录音和局域网权限，以及识别和翻译是否可用。"
            return
        }
        val detected = if (osc.automatic) discovery.devices.singleOrNull { it.target == expectedTarget } else null
        val connection = captionRoute.open(peer, detected)
        if (connection == null) {
            voiceNotice = "目标与手机不在同一可用的 Wi-Fi 或以太网子网。"
            return
        }
        prepareExtensionSpeech()
        val ticket = voiceTickets.incrementAndGet()
        val run = VoiceTranslation(scope, source, currentRecognizer(), currentTranslator(), choices,
            onlineSpeech = routes.cloud(true), onlineText = routes.cloud(false),
            onOnlineError = onlineChime::play,
            onCaption = { generation, block, pages ->
                if (voiceTicket == ticket) {
                    if (chat.locked) voice?.discardUnsent(generation)
                    else captionDelivery?.offer(generation, block, pages)
                }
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
                chat.sendVoice(address, page, connection.bind) { send ->
                    run.sendIfCurrent(generation, { (source !is BrowserAudio || source.alive()) && isLatest() }, send)
                }
            }
        }, onSent = { lastVoiceCaption = it }, onFailure = {
            if (voiceTicket == ticket) stopVoice("发往 VRChat 的 OSC 消息失败，已停止翻译。请检查连接后重试。")
        }, awaitWire = chat::awaitChatReadingWindow, capturedAt = { run.captionCapturedAt },
            onDropped = run::discardUnsent)
        voiceNotice = "正在启动麦克风服务…"
        voiceTicket = ticket
        voice = run
        val begin = {
            voiceNotice = ""
            val readMute: (suspend () -> Boolean?)? = if (followGameMic) {
                { connection.readMuted(expectedTarget) { discovery.devices } }
            } else null
            run.start(readMute)
        }
        if (source is BrowserAudio) {
            // Web control already owns the service. Use the same game connection, without
            // acquiring the Android microphone or requesting its foreground permission.
            begin()
            return
        }
        startVoiceCapture = begin
        try {
            app.startForegroundService(Intent(app, VoiceTranslationService::class.java)
                .putExtra(VoiceTranslationService.TICKET, ticket).putExtra(VoiceTranslationService.PICO, pico))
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
        captionRoute.close()
        voice = null
        voiceNotice = reason
        startVoiceCapture = null
        voiceStartup?.cancel()
        voiceStartup = null
        if (stopService && !webMicrophone.captioning) app.stopService(Intent(app, VoiceTranslationService::class.java))
        webMicrophone.captionStopped(active)
        if (screen == null) {
            refreshExtensionDiscovery()
            if (!remote.enabled()) discovery.stop()
        }
    }

    private fun applyDiscoveredTarget() {
        if (!discovery.searching) captionRoute.checkSource(discovery.devices)
        if (targetLocked || discovery.searching) return
        if (osc.automatic) osc.applyDiscovery(osc.preferred(discovery.devices))
        else osc.matchLocalGame(discovery.devices)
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
        putBoolean("faceMode", ui.faceMode)
        putBoolean("enhancedFace", ui.enhancedFace)
        putString("holisticDevice", ui.faceDevices.holistic.name)
        putString("glrDevice", ui.faceDevices.glr.name)
        putBoolean("faceHands", ui.faceHands)
        putBoolean("faceUpper", ui.faceUpper)
        putBoolean("nativeFace", ui.nativeFace)
        putBoolean("faceExpressions", ui.expressions)
        putString("trackingPoints", ui.points.toString())
        putInt("trackerMask", ui.customMask)
        putString("model", ui.model.name)
        putString("smoothing", ui.profile.name)
    }

    fun setTarget(target: OscTarget): Boolean {
        if (targetLocked) return false
        osc.save(target)
        osc.matchLocalGame(discovery.devices)
        chat.stop()
        return true
    }

    private fun connectionChanged() {
        if (monitor.running) webQuest.close()
        if (!monitor.running || monitor.retry > 0) chat.telemetryDisconnected()
        updateService()
    }

    private fun onWebChanged(message: String) {
        webInfo = message
        if (!remote.enabled()) {
            webQuest.close()
            webServices.close()
            webModelControl = false
            webMicrophone.grant(false)
            peer = ""
            if (chat.liveWeb) chat.setLive(false)
        }
        refreshDiscovery()
        updateService()
    }

    private fun request(client: String, request: JSONObject, secure: Boolean, photo: ByteArray?): CompletableFuture<JSONObject> {
        // ControlServer only dispatches requests from the first browser's IP.
        peer = client
        if (photo != null) {
            val accepted = secure && webServices.benchmarks.photo(request.getString("ticket"), photo)
            return CompletableFuture.completedFuture(JSONObject().put("accepted", accepted))
        }
        return if (request.optString("action") == "estimate") scope.future { webEstimate(request) }
        else CompletableFuture.completedFuture(webRequest(request, secure))
    }

    fun webInputChanged() = updateService()

    private fun updateService() {
        // SessionService can only promote and stop the process-wide owner.
        if (stopping || current !== this) return
        val state = (if (monitor.running) 1 else 0) + (if (remote.enabled()) 2 else 0) +
            (if (chat.publishing) 4 else 0) + (if (sharing.active) 8 else 0) +
            (if (extensionSharing.active) 16 else 0) + (if (heart.running) 32 else 0) +
            (if (webMicrophone.active) 64 else 0) + (monitor.retry shl 7)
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

    internal fun close() {
        stopAll()
        discovery.stop()
        scope.cancel()
        if (current === this) current = null
    }

    fun stopAll() {
        stopping = true
        webMicrophone.grant(false)
        sharing.stop()
        offline.stop()
        cancelDictation()
        stopVoice()
        extensionHost.close()
        extensionPackages.discard()
        components.pauseAll()
        chat.stop()
        monitor.stop()
        heart.stop()
        webQuest.close()
        remote.close()
        screen?.closeCamera()
        stopping = false
        updateService()
    }
}
