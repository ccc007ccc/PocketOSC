package io.pocketosc

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.pocketosc.chat.ChatSession
import io.pocketosc.chat.PhraseStore
import io.pocketosc.components.ComponentLibrary
import io.pocketosc.components.ModelLibrary
import io.pocketosc.extensions.ExtensionRegistry
import io.pocketosc.extensions.ExtensionAdapterRegistry
import io.pocketosc.extensions.ExtensionPackageManager
import io.pocketosc.extensions.ExtensionIndexRepository
import io.pocketosc.extensions.HttpsExtensionIndexTransport
import io.pocketosc.extensions.ExtensionSource
import io.pocketosc.extensions.ExtensionCapability
import io.pocketosc.extensions.ExtensionManifest
import io.pocketosc.extensions.ExtensionRecognizer
import io.pocketosc.extensions.ExtensionRuntime
import io.pocketosc.extensions.ExtensionTranslator
import io.pocketosc.extensions.LanExtensionClient
import io.pocketosc.extensions.LanExtensionDiscovery
import io.pocketosc.extensions.LanExtensionHost
import io.pocketosc.extensions.ExtensionRecord
import io.pocketosc.extensions.ExtensionStatus
import io.pocketosc.extensions.SharedPreferencesExtensionRecordStore
import io.pocketosc.extensions.SharedPreferencesExtensionIndexCacheStore
import io.pocketosc.extensions.SharedPreferencesExtensionIndexSourceStore
import io.pocketosc.extensions.ExtensionTask
import io.pocketosc.extensions.ExtensionUnavailableException
import io.pocketosc.extensions.ExtensionRouting
import io.pocketosc.extensions.SharedPreferencesExtensionRouteStore
import io.pocketosc.i18n.LocalePreferences
import io.pocketosc.network.CaptionRoute
import io.pocketosc.network.OscDevice
import io.pocketosc.network.OscDiscovery
import io.pocketosc.network.OscSettings
import io.pocketosc.network.OscTarget
import io.pocketosc.online.ModelRouting
import io.pocketosc.online.OnlineChime
import io.pocketosc.online.OnlineModels
import io.pocketosc.online.OnlineProvider
import io.pocketosc.online.extensionRecognizer
import io.pocketosc.online.extensionTranslator
import io.pocketosc.online.OnlineRetry
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.benchmarkPose
import io.pocketosc.quest.QuestMonitor
import io.pocketosc.service.SessionService
import io.pocketosc.service.VoiceTranslationService
import io.pocketosc.sharing.*
import io.pocketosc.solve.PoseSolver.Smoothing
import io.pocketosc.translation.*
import io.pocketosc.ui.settings.SettingsNotices
import io.pocketosc.ui.settings.UPDATE_NOTICE
import io.pocketosc.updates.ReleaseWatcher
import io.pocketosc.web.RemotePanel
import io.pocketosc.web.WebQuest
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
) {
    companion object {
        private val voiceTickets = AtomicLong()
        var current: PocketSession? = null
            private set
        @JvmStatic fun get(context: Context, name: String): PocketSession {
            current?.let {
                if (it.name == name) return it
                it.close()
            }
            return PocketSession(context.applicationContext as Application, name).also { current = it }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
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
    val ui = TrackingState().apply {
        height = prefs.getString("height", "").orEmpty()
        model = PoseModels.values().find { it.name == prefs.getString("model", "") } ?: PoseModels.FULL
        points = prefs.getString("trackingPoints", "5")?.toIntOrNull()?.takeIf { it in listOf(3, 5, 6) } ?: 5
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
    val components = ComponentLibrary.get(app)
    val models = ModelLibrary(components)
    /** External engines are registered and routed independently from official models. */
    val extensions = ExtensionRegistry(SharedPreferencesExtensionRecordStore(prefs))
    val extensionPackages = ExtensionPackageManager(app)
    val extensionIndexes = ExtensionIndexRepository(HttpsExtensionIndexTransport(),
        SharedPreferencesExtensionIndexCacheStore(prefs), SharedPreferencesExtensionIndexSourceStore(prefs))
    val extensionRoutes = ExtensionRouting(SharedPreferencesExtensionRouteStore(prefs), extensions,
        busy = {
            voice != null || dictation?.busy == true || chat.live || chat.locked || chat.composing ||
                ui.active || sharing.active || offline.switching || benchmarkRunning
        },
        changed = ::syncLocalModelUse)
    val osc = OscSettings(prefs)
    val discovery = OscDiscovery(app, scope, ::applyDiscoveredTarget)
    val phrases = PhraseStore(prefs)
    private val captionRoute = CaptionRoute(app) { stopVoice(it) }
    val monitor = QuestMonitor(app, prefs, scope, ::connectionChanged)
    val sharing = ModelSharing(app, scope, { lanGranted }, ::updateService, ::lostModels, name)
    val offline = OfflineModels(app, prefs, components, scope,
        occupied = ::modelsOccupied, captioning = { voice != null || sharing.hosting != null },
        translating = { chat.translate })
    private fun modelsOccupied() = dictation?.busy == true || chat.live || chat.locked || chat.composing || ui.active
    val routes = ModelRouting(accounts, { offlineBenchmarkBlocked }) { speech, text ->
        chatRetry = OnlineRetry(onlineChime::play)
        offline.localTasks(speech && extensionRoutes.speech.isLocal, text && extensionRoutes.translation.isLocal)
    }
    /** Runtime bindings are optional. A selected extension with no binding stays unavailable. */
    val extensionAdapters = ExtensionAdapterRegistry()
    private val lanExtensionClients = mutableMapOf<String, Pair<LanExtensionHost, LanExtensionClient>>()
    private val lanExtensionRouteIds = mutableSetOf<String>()
    val lanExtensionDiscovery = LanExtensionDiscovery(app, scope, ::syncLanExtensions)

    init {
        extensionPackages.reconcile(extensions)
        syncLocalModelUse()
        syncBuiltInExtensions()
        scope.launch {
            snapshotFlow {
                accounts.revision to (OnlineProvider.entries.flatMap { provider ->
                    listOf(accounts.extensionAvailable(provider, true), accounts.extensionAvailable(provider, false))
                } + SpeechBackend.entries.map(offline::backendReady) + TextModel.entries.map(offline::textReady))
            }.collect { syncBuiltInExtensions() }
        }
        if (lanGranted && (extensionRoutes.speech.extensionId?.startsWith("lan:") == true ||
            extensionRoutes.translation.extensionId?.startsWith("lan:") == true)) {
            lanExtensionDiscovery.start()
        }
    }

    private fun syncLocalModelUse() {
        offline.localTasks(routes.local(true) && extensionRoutes.speech.isLocal,
            routes.local(false) && extensionRoutes.translation.isLocal)
    }

    private fun syncBuiltInExtensions() {
        val desired = linkedMapOf<String, ExtensionRecord>()
        val resources = LocalePreferences.localized(app).resources
        val cloudLabel = resources.getString(R.string.extensions_runtime_cloud)
        val offlineLabel = resources.getString(R.string.extensions_runtime_offline)
        val speechLabel = resources.getString(R.string.extensions_speech)
        val translationLabel = resources.getString(R.string.extensions_translation)
        fun add(id: String, name: String, capability: ExtensionCapability, runtime: ExtensionRuntime,
                available: Boolean = true) {
            val manifest = ExtensionManifest(id = id, name = name, version = "1.0.0",
                capabilities = setOf(capability), runtimes = setOf(runtime))
            desired[id] = ExtensionRecord(manifest,
                if (available) ExtensionStatus.INSTALLED else ExtensionStatus.UNAVAILABLE,
                routeId = id, source = ExtensionSource.BUILTIN)
        }

        OnlineProvider.entries.forEach { provider ->
            val suffix = provider.name.lowercase()
            if (accounts.extensionAvailable(provider, speech = true)) {
                val id = "builtin.cloud.$suffix.speech"
                add(id, "${provider.title} · $cloudLabel $speechLabel", ExtensionCapability.SPEECH_RECOGNITION,
                    ExtensionRuntime.CLOUD)
                if (extensionAdapters.recognizer(id) == null) extensionAdapters.register(id,
                    recognizer = accounts.extensionRecognizer(provider))
            }
            if (accounts.extensionAvailable(provider, speech = false)) {
                val id = "builtin.cloud.$suffix.translation"
                add(id, "${provider.title} · $cloudLabel $translationLabel", ExtensionCapability.TRANSLATION,
                    ExtensionRuntime.CLOUD)
                if (extensionAdapters.translator(id) == null) extensionAdapters.register(id,
                    translator = accounts.extensionTranslator(provider))
            }
        }
        SpeechBackend.entries.forEach { backend ->
            val id = "builtin.offline.${backend.name.lowercase()}.speech"
            val ready = offline.backendReady(backend)
            add(id, "${backend.title} · $offlineLabel $speechLabel", ExtensionCapability.SPEECH_RECOGNITION,
                ExtensionRuntime.OFFLINE, ready)
            if (ready && extensionAdapters.recognizer(id) == null) {
                offline.extensionRecognizer(backend)?.let { extensionAdapters.register(id, recognizer = it) }
            } else if (!ready) extensionAdapters.remove(id)
        }
        TextModel.entries.forEach { model ->
            val id = "builtin.offline.${model.name.lowercase()}.translation"
            val ready = offline.textReady(model)
            add(id, "Hy-MT3 ${model.title} · $offlineLabel $translationLabel", ExtensionCapability.TRANSLATION,
                ExtensionRuntime.OFFLINE, ready)
            if (ready && extensionAdapters.translator(id) == null) {
                offline.extensionTranslator(model)?.let { extensionAdapters.register(id, translator = it) }
            } else if (!ready) extensionAdapters.remove(id)
        }

        extensions.installed.filter { it.source == ExtensionSource.BUILTIN && it.routeId !in desired }
            .forEach { stale ->
                extensionAdapters.remove(stale.routeId)
                extensions.remove(stale.routeId)
            }
        desired.values.forEach { record ->
            if (extensions.find(record.routeId) != record) extensions.put(record)
        }
    }

    fun startExtensionDiscovery() {
        if (lanGranted) lanExtensionDiscovery.start()
    }

    private fun syncLanExtensions() {
        val hosts = lanExtensionDiscovery.devices
        val nextIds = hosts.mapTo(linkedSetOf()) { it.routeId }
        (lanExtensionRouteIds - nextIds).forEach { id ->
            lanExtensionClients.remove(id)
            extensionAdapters.remove(id)
            extensions.updateStatus(id, ExtensionStatus.UNAVAILABLE)
        }
        hosts.forEach { host ->
            extensions.put(ExtensionRecord(host.manifest, ExtensionStatus.INSTALLED, host.routeId,
                ExtensionSource.LAN, "${host.endpoint.address.hostAddress}:${host.endpoint.port}"))
            val old = lanExtensionClients[host.routeId]
            if (old?.first != host) {
                val client = LanExtensionClient(host)
                lanExtensionClients[host.routeId] = host to client
                extensionAdapters.register(host.routeId, client, client)
            }
        }
        lanExtensionRouteIds.clear()
        lanExtensionRouteIds.addAll(nextIds)
    }
    private fun extensionRecognizer(): Recognizer? {
        val id = extensionRoutes.speech.extensionId ?: return null
        val record = extensions.find(id) ?: return null
        val adapter = extensionAdapters.recognizer(id) ?: when (record.source) {
            ExtensionSource.PACKAGE -> extensionPackages.serviceClient(record.manifest)
            ExtensionSource.BUILTIN -> builtInRecognizer(record)?.also { extensionAdapters.register(id, recognizer = it) }
            ExtensionSource.LAN -> null
        }
        return adapter?.let(::ExtensionRecognizerAdapter)
    }
    private fun extensionTranslator(): Translator? {
        val id = extensionRoutes.translation.extensionId ?: return null
        val record = extensions.find(id) ?: return null
        val adapter = extensionAdapters.translator(id) ?: when (record.source) {
            ExtensionSource.PACKAGE -> extensionPackages.serviceClient(record.manifest)
            ExtensionSource.BUILTIN -> builtInTranslator(record)?.also { extensionAdapters.register(id, translator = it) }
            ExtensionSource.LAN -> null
        }
        return adapter?.let(::ExtensionTranslatorAdapter)
    }

    private fun builtInRecognizer(record: ExtensionRecord): ExtensionRecognizer? {
        val id = record.routeId
        if (id.startsWith("builtin.cloud.") && id.endsWith(".speech")) {
            val name = id.removePrefix("builtin.cloud.").removeSuffix(".speech")
            val provider = OnlineProvider.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
            return if (accounts.extensionAvailable(provider, speech = true)) accounts.extensionRecognizer(provider) else null
        }
        if (id.startsWith("builtin.offline.") && id.endsWith(".speech")) {
            val name = id.removePrefix("builtin.offline.").removeSuffix(".speech")
            val backend = SpeechBackend.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
            return offline.extensionRecognizer(backend)
        }
        return null
    }

    private fun builtInTranslator(record: ExtensionRecord): ExtensionTranslator? {
        val id = record.routeId
        if (id.startsWith("builtin.cloud.") && id.endsWith(".translation")) {
            val name = id.removePrefix("builtin.cloud.").removeSuffix(".translation")
            val provider = OnlineProvider.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
            return if (accounts.extensionAvailable(provider, speech = false)) accounts.extensionTranslator(provider) else null
        }
        if (id.startsWith("builtin.offline.") && id.endsWith(".translation")) {
            val name = id.removePrefix("builtin.offline.").removeSuffix(".translation")
            val model = TextModel.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
            return offline.extensionTranslator(model)
        }
        return null
    }
    private fun extensionReady(task: ExtensionTask): Boolean {
        val id = extensionRoutes.route(task).extensionId ?: return true
        if (!extensions.supports(id, task)) return false
        return when (task) {
            ExtensionTask.SPEECH -> extensionRecognizer() != null
            ExtensionTask.TRANSLATION -> extensionTranslator() != null
        }
    }
    // Resolve the exact approved session. Never substitute a new peer at the same address,
    // fall back to a paid provider or load a local model after a disconnect.
    private fun clientFor(speech: Boolean) = sharing.client?.takeIf { it.peer === routes.peer(speech) }
    private fun currentRecognizer(): Recognizer = when {
        extensionRoutes.speech.extensionId != null -> extensionRecognizer()
            ?: throw ExtensionUnavailableException(extensionRoutes.speech.extensionId!!)
        routes.peer(true) != null -> clientFor(true) ?: throw SharedModelFailure()
        else -> routes.speech?.let(routes.accounts::recognizer) ?: offline.recognizer
    }
    private fun currentTranslator(): Translator = when {
        extensionRoutes.translation.extensionId != null -> extensionTranslator()
            ?: throw ExtensionUnavailableException(extensionRoutes.translation.extensionId!!)
        routes.peer(false) != null -> clientFor(false) ?: throw SharedModelFailure()
        else -> routes.translation?.let(routes.accounts::translator) ?: offline.translator
    }
    val dictationReady get() = !offline.switching && if (extensionRoutes.speech.extensionId != null)
        extensionReady(ExtensionTask.SPEECH)
    else if (routes.peer(true) != null)
        clientFor(true) != null && lanGranted else routes.speech != null || offline.dictationReady
    val translationModelReady get() = !offline.switching && if (extensionRoutes.translation.extensionId != null)
        extensionReady(ExtensionTask.TRANSLATION)
    else if (routes.peer(false) != null)
        clientFor(false) != null && lanGranted else routes.translation != null || offline.translationModelReady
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

    private fun lostModels(peer: ModelPeer) {
        val speech = routes.peer(true) === peer
        val text = routes.peer(false) === peer
        if (speech || text) stopVoice(SHARED_LOST)
        if (speech && dictation?.busy == true) cancelDictation()
        if (text && chat.translate) chat.stop()
    }
    val speechBackend get() = offline.speechBackend
    /** The optional NPU extension is selected independently of a model's required files. */
    fun npuRuntimeInUse(id: String) = id == offline.npuDownloadId &&
        (offline.npuSelected || offline.switching || benchmarkRunning)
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
        translator = Translator { source, target ->
            val selected = routes.translation
            if (selected == null) currentTranslator().translate(source, target)
            else {
                val adapter = routes.accounts.translator(selected)
                chatRetry.run {
                    if (routes.translation != selected) throw CancellationException("Online route changed")
                    adapter.translate(source, target)
                }
            }
        },
        installed = { translationModelReady }, allowed = { lanGranted }, online = { routes.translation != null },
        inferenceReserved = { benchmarkRunning || offline.switching }, voiceActive = { voice != null }, dictationActive = { dictation?.busy == true },
        manualPriority = { holdMs ->
            voice?.manualPriority()
            captionDelivery?.yieldToManual(holdMs)
        }, changed = ::updateService)
    var webInfo by mutableStateOf("")
        private set
    var peer by mutableStateOf("")
        private set
    // One explicit phone grant per web session. It is never persisted.
    var webModelControl by mutableStateOf(false)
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
    val remote = RemotePanel(app, ::onWebChanged, ::request)
    val ongoing get() = monitor.running || remote.enabled() || chat.publishing || sharing.active
    private var lastStatus = 0
    private var stopping = false

    init {
        scope.launch {
            snapshotFlow { targetLocked }.collect { if (!it) applyDiscoveredTarget() }
        }
        if (routes.online) offline.localTasks(routes.speech == null, routes.translation == null)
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
            cancelDictation()
            if (!chat.liveWeb) chat.setLive(false)
            activity.clear()
        }
        refreshDiscovery()
        monitor.save()
        saveTracking()
    }

    val targetLocked get() = ui.active || chat.locked || chat.live || voice != null || dictation?.busy == true
    val targetLockHint get() = when {
        voice != null -> "请先停止语音翻译，再修改目标。"
        dictation?.busy == true -> "请结束语音输入，再修改目标。"
        chat.live -> "请先关闭实时显示，再修改目标。"
        chat.sending -> "请先结束当前发送，再修改目标。"
        else -> "请先停止追踪和广播，再修改目标。"
    }
    val lanGranted get() = Build.VERSION.SDK_INT < 37 ||
        app.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    fun refreshDiscovery() {
        if (!lanGranted) {
            if (sharing.active || sharing.discovery.running) sharing.stop(ShareProblem.NETWORK)
            stopVoice("已失去局域网权限，录音已停止。")
            chat.setLive(false)
        }
        if (lanGranted && (screen != null || remote.enabled() || voice != null)) discovery.start() else discovery.stop()
    }

    fun startDictation(feedback: (VoiceDictation.Cue) -> Unit,
                       source: AudioSource = AndroidAudioSource(timestamped = false)): Boolean {
        val activity = screen ?: return false
        if (benchmarkRunning || voice != null || dictation?.busy == true || ui.page != Page.TEXT ||
            chat.blocksInput || chat.composing || chat.live || !dictationReady ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !activity.hasWindowFocus() ||
            app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        if (!chat.takeEditor(false)) return false
        dictation?.cancel()
        dictation = VoiceDictation(source, currentRecognizer(),
            live = routes.local(true) || extensionRoutes.speech.extensionId != null,
            online = routes.speech != null,
            onOnlineError = onlineChime::play, feedback = feedback)
            .also { it.start(scope) }
        return true
    }

    fun finishDictation() { dictation?.finish() }

    fun cancelDictation() {
        dictation?.cancel()
        dictation = null
    }

    fun startVoice(expectedTarget: OscTarget, choices: TranslationOptions, source: AudioSource = AndroidAudioSource()) {
        val activity = screen ?: return
        if (voice != null || ui.page != Page.CAPTIONS || choices != captionOptions ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (benchmarkRunning || dictation?.busy == true || chat.locked || chat.live || osc.target != expectedTarget) {
            voiceNotice = "请结束当前发送、实时显示或测速，并确认 VRChat 目标后重试。"
            return
        }
        val address = expectedTarget.endpoint ?: return
        val peer = address.address as? Inet4Address ?: return
        if (!speechReady || !lanGranted || app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voiceNotice = "无法开始录音，请检查录音和局域网权限，以及识别和翻译是否可用。"
            return
        }
        val detected = if (osc.automatic) discovery.devices.singleOrNull { it.target == expectedTarget } else null
        val connection = captionRoute.open(peer, detected)
        if (connection == null) {
            voiceNotice = "目标与手机不在同一可用的 Wi-Fi 或以太网子网。"
            return
        }
        val ticket = voiceTickets.incrementAndGet()
        val run = VoiceTranslation(scope, source, currentRecognizer(), currentTranslator(), choices,
            onlineSpeech = routes.speech != null, onlineText = routes.translation != null,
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
                    run.sendIfCurrent(generation, isLatest, send)
                }
            }
        }, onSent = { lastVoiceCaption = it }, onFailure = {
            if (voiceTicket == ticket) stopVoice("发往 VRChat 的 OSC 消息失败，已停止翻译。请检查连接后重试。")
        }, awaitWire = chat::awaitChatReadingWindow, capturedAt = { run.captionCapturedAt },
            onDropped = run::discardUnsent)
        voiceNotice = "正在启动麦克风服务…"
        voiceTicket = ticket
        voice = run
        startVoiceCapture = {
            voiceNotice = ""
            val readMute: (suspend () -> Boolean?)? = if (followGameMic) {
                { connection.readMuted(expectedTarget) { discovery.devices } }
            } else null
            run.start(readMute)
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
        captionRoute.close()
        voice = null
        voiceNotice = reason
        startVoiceCapture = null
        voiceStartup?.cancel()
        voiceStartup = null
        if (stopService) app.stopService(Intent(app, VoiceTranslationService::class.java))
        if (screen == null && !remote.enabled()) discovery.stop()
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
        putString("trackingPoints", ui.points.toString())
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
            webModelControl = false
            peer = ""
            if (chat.liveWeb) chat.setLive(false)
        }
        refreshDiscovery()
        updateService()
    }

    private fun request(client: String, request: JSONObject): CompletableFuture<JSONObject> {
        // ControlServer only dispatches requests from the first browser's IP.
        peer = client
        return if (request.optString("action") == "estimate") scope.future { webEstimate(request) }
        else CompletableFuture.completedFuture(webRequest(request))
    }

    private fun updateService() {
        // SessionService can only promote and stop the process-wide owner.
        if (stopping || current !== this) return
        val state = (if (monitor.running) 1 else 0) + (if (remote.enabled()) 2 else 0) +
            (if (chat.publishing) 4 else 0) + (if (sharing.active) 8 else 0) + (monitor.retry shl 4)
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
        lanExtensionDiscovery.stop()
        extensionAdapters.closeAll()
        extensionPackages.close()
        scope.cancel()
        if (current === this) current = null
    }

    fun stopAll() {
        stopping = true
        sharing.stop()
        offline.stop()
        cancelDictation()
        stopVoice()
        extensions.installed.filter { it.source == ExtensionSource.BUILTIN }
            .forEach { extensionAdapters.remove(it.routeId) }
        components.pauseAll()
        chat.stop()
        monitor.stop()
        webQuest.close()
        remote.close()
        screen?.closeCamera()
        stopping = false
        updateService()
    }
}
