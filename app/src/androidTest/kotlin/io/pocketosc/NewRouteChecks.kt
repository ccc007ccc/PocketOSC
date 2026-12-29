package io.pocketosc

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.os.SystemClock
import io.pocketosc.chat.Chatbox
import io.pocketosc.chat.Delivery
import io.pocketosc.extensions.*
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.withTimeout
import io.pocketosc.components.ComponentLibrary
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.online.*
import io.pocketosc.translation.TranslationOptions
import io.pocketosc.web.webRequest
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Exercise the actual controller dispatcher without starting a server, activity or microphone. */
internal object NewRouteChecks {
    private const val HOST = "pocketosc-route-check.example"
    private const val TOKEN = "synthetic-route-check-only"
    private const val ORIGINAL = "synthetic-original"
    private const val TICKET = "0123456789abcdef0123456789abcdef"
    private const val PHONE_ONLY = "在线服务只能在手机上使用。"
    private const val NO_GRANT = "请在手机的网页控制中允许管理离线模型。"
    private val profile = OnlineProfile(OnlineProvider.CUSTOM, "https://$HOST/private-fixture/v1",
        "synthetic-mt", "synthetic-asr", SpeechApi.TRANSCRIPTIONS)

    /** No persisted account. Count even an attempt to authorize a call. Never open a socket for HTTPS. */
    private class Account : OnlineRecords, OnlineKeys {
        private val attempts = AtomicInteger()
        private var record: OnlineRecord? = null
        private var secret: SecretKey? = null
        val models = OnlineModels(OnlineVault(this, this), OnlineHttp {
            attempts.incrementAndGet()
            throw IOException("Transport disabled in route checks")
        })

        override fun read(provider: OnlineProvider) = record?.takeIf { it.profile.provider == provider }
        override var selected = SelectedProviders()
        override fun write(record: OnlineRecord, selected: SelectedProviders) {
            this.record = record
            this.selected = selected
        }
        override fun key(provider: OnlineProvider, create: Boolean): SecretKey {
            check(provider == profile.provider)
            if (create) secret = KeyGenerator.getInstance("AES").generateKey() else attempts.incrementAndGet()
            return checkNotNull(secret)
        }
        override fun delete(provider: OnlineProvider) { secret = null }

        fun checkPrivate(response: JSONObject) {
            val serialized = response.toString().replace("\\/", "/")
            check(HOST !in serialized && "private-fixture" !in serialized && TOKEN !in serialized &&
                checkNotNull(record?.sealed) !in serialized) { "Web response exposed private account data" }
            check(attempts.get() == 0) { "A web control attempted to use a cloud account" }
        }
    }

    @JvmStatic fun run(test: Instrumentation) {
        val app = test.targetContext.applicationContext as Application
        check(app.packageName == "io.pocketosc.check")
        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()
        val name = "web-route-check-${UUID.randomUUID()}"
        val account = Account()
        runBlocking { account.models.save(profile, TOKEN) }
        try {
            DatagramSocket(0, InetAddress.getByName(LOCAL_OSC_HOST)).use { udp ->
                val session = ui {
                    check(ComponentLibrary.get(app).requested.isEmpty()) { "Use an idle check APK" }
                    PocketSession(app, name, account.models)
                }
                val browser = Browser(session, account)
                fun awaitEditable() {
                    val deadline = SystemClock.elapsedRealtime() + 5_000
                    while (!ui { session.routes.editable }) {
                        check(SystemClock.elapsedRealtime() < deadline) { "Session is still busy" }
                        SystemClock.sleep(25)
                    }
                }
                try {
                    awaitEditable()
                    ui {
                        check(session.lanGranted) { "Allow local network access in the check APK" }
                        check(session.setTarget(OscTarget(LOCAL_OSC_HOST, udp.localPort)))
                        browser.pairingPrivacy()
                        browser.runtimeControls()
                        browser.cloudControls()
                        browser.webLive()
                        browser.phoneLive()
                    }
                    // Let the phone's 1.2 s online translation debounce expire with the web draft in place.
                    udp.soTimeout = 1_800
                    val packet = DatagramPacket(ByteArray(1024), 1024)
                    try {
                        udp.receive(packet)
                        error("A blocked web action published a message")
                    } catch (_: SocketTimeoutException) { /* No publication expected. */ }
                    ui { browser.stopAndSendOriginal() }
                    udp.soTimeout = 4_000
                    packet.length = packet.data.size
                    udp.receive(packet)
                    check(packet.data.copyOf(packet.length).contentEquals(Chatbox.packet(ORIGINAL, publish = true)))
                    awaitEditable()
                    ui { browser.returnToLocal() }
                    val manifest = ExtensionManifest("org.example.fixture", "Fixture", version = BuildConfig.VERSION_NAME,
                        packageName = app.packageName, serviceClass = "io.pocketosc.FixtureExtension",
                        capabilities = ExtensionCapability.entries.toSet(), runtimes = setOf(ExtensionRuntime.OFFLINE))
                    val android = ExtensionPackageManager(app)
                    val info = checkNotNull(android.installed(manifest))
                    val identity = ExtensionIdentity(ExtensionApkContract.signer(info), info.longVersionCode,
                        java.io.File(checkNotNull(info.applicationInfo).sourceDir).apkDigest())
                    val fixture = ExtensionRecord(manifest, identity = identity)
                    val descriptor = checkNotNull(android.checkInstalled(fixture)).descriptor
                    check(android.checkInstalled(fixture.copy(identity = identity.copy(signerSha256 = "0".repeat(64)))) == null)
                    ui { check(session.extensions.register(fixture)) }
                    fun refresh() = runBlocking { ui { session.extensionPackages.refresh() }.join() }
                    refresh()
                    ui { session.extensionPackages.toggle(fixture) }
                    refresh()
                    ui {
                        val disabled = checkNotNull(session.extensions.find(manifest.id))
                        check(disabled.status == ExtensionStatus.DISABLED)
                        val store = SharedPreferencesExtensionRecordStore(app.getSharedPreferences(name, Context.MODE_PRIVATE))
                        check(store.read().single() == disabled)
                        check(session.extensionPackages.serviceClient(disabled) == null)
                        session.extensionPackages.toggle(disabled)
                    }
                    refresh()
                    val client = ui { checkNotNull(session.extensionPackages.serviceClient(fixture)) }
                    runBlocking {
                        withTimeout(8_000) {
                            val recognition = client.open(RecognitionRequest())
                            try {
                                recognition.pushAudio(AudioFrame(ByteArray(AudioFrame.FRAME_BYTES)))
                                recognition.finish()
                                check(recognition.events.last() == RecognitionEvent.Final("done"))
                            } finally { recognition.cancel() }
                        }
                    }
                    // A reply that never arrives must not hold a binding or poison later requests.
                    val stalled = ExtensionServiceClient(app, descriptor, timeoutMs = 500)
                    runBlocking {
                        // Keep a second binding alive so unbind alone cannot stop a pending translation.
                        val parallel = client.open(RecognitionRequest())
                        try {
                            val error = runCatching { stalled.translate(TranslationRequest("stall", "en", "zh")) }.exceptionOrNull()
                            check(error is ExtensionUnavailableException)
                            check(client.translate(TranslationRequest("check-cancel", "en", "zh")).text == "cancelled")
                            parallel.pushAudio(AudioFrame(ByteArray(AudioFrame.FRAME_BYTES)))
                            parallel.finish()
                            check(withTimeout(5_000) { parallel.events.last() } == RecognitionEvent.Final("done"))
                        } finally {
                            parallel.cancel()
                            stalled.close()
                        }
                        check(runCatching { stalled.open(RecognitionRequest()) }.isFailure)
                    }
                    ui { browser.sendWithExtension(manifest) }
                    udp.soTimeout = 8_000
                    packet.length = packet.data.size
                    udp.receive(packet)
                    check(packet.data.copyOf(packet.length).contentEquals(Chatbox.packet("你好", publish = true)))
                    awaitEditable()
                    ui { browser.checkUnavailableExtension(manifest) }
                } finally {
                    ui { session.close() }
                }
            }
        } finally {
            // Drain asynchronous preference writes before deleting the temporary file.
            try {
                check(app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit())
            } finally {
                app.deleteSharedPreferences(name)
                runBlocking { account.models.deleteKey(profile.provider) }
            }
        }
    }

    private class Browser(private val session: PocketSession, private val account: Account) {
        private val chat get() = session.chat
        private val routes get() = session.routes
        private val captions = TranslationOptions(listOf("ja", "ko"), showOriginal = true, labels = true)

        private fun request(action: String, body: JSONObject = JSONObject(), error: String? = null): JSONObject {
            val response = session.webRequest(body.put("action", action))
            account.checkPrivate(response)
            check(if (error == null) !response.has("error") else response.optString("error") == error) {
                "Unexpected controller result for $action"
            }
            return response
        }

        private fun state(asr: Boolean, mt: Boolean, language: String = "zh"): JSONObject {
            val result = request("state", JSONObject().put("full", true).put("uiLanguage", language))
            val offline = result.getJSONObject("offline")
            check(offline.getBoolean("allowed") == session.webModelControl)
            check(offline.getBoolean("asrCloud") == asr && offline.getBoolean("mtCloud") == mt)
            for ((key, selected, model) in listOf(
                Triple("asr", asr, profile.speechModel), Triple("mt", mt, profile.translationModel))) {
                val engine = offline.getJSONObject(key)
                if (selected) {
                    check(engine.getBoolean("ready") && !engine.getBoolean("canWarm"))
                    check(engine.getString("label") == profile.provider.title + " · " + model)
                } else check(model !in result.toString()) { "Web exposed an unused account model" }
            }
            if (asr && mt) check(offline.getJSONArray("captionPack").length() == 0)
            val voice = result.getJSONObject("voice")
            check(voice.keys().asSequence().toSet() == setOf("active", "capturing", "ticket", "caption", "preferences", "followGameMic", "gameMic", "onlineNotice"))
            check(!voice.getBoolean("active") && !voice.getBoolean("capturing") && voice.getString("caption").isEmpty())
            check(voice.getString("gameMic") == "OFF" && voice.getString("onlineNotice").isEmpty())
            check(!result.getBoolean("phoneDictation"))
            return voice.getJSONObject("preferences")
        }

        private fun target() = JSONObject().put("revision", chat.revision).put("address", LOCAL_OSC_HOST)
            .put("port", session.osc.target.port)
        private fun text(value: String) = target().put("telemetry", false).put("sound", chat.input.sound)
            .put("seconds", chat.input.seconds).put("plain", value).put("template", chat.input.template)
        private fun options(live: Boolean, translate: Boolean, split: Boolean = chat.split) =
            target().put("live", live).put("translate", translate).put("split", split)
                .put("confirmed", true).put("liveTicket", TICKET).put("liveEpoch", chat.webLiveEpoch)
        private fun preferences(previous: JSONObject) = JSONObject().put("previous", previous)
            .put("preferences", JSONObject().put("targets", JSONArray(captions.targets))
                .put("original", captions.showOriginal).put("labels", captions.labels))

        fun sendWithExtension(manifest: ExtensionManifest) {
            check(routes.select(false, profile))
            check(session.extensions.find(manifest.id)?.status == ExtensionStatus.INSTALLED)
            check(session.extensionRoutes.select(ExtensionTask.TRANSLATION, manifest.id))
            check(routes.translation == null && !routes.local(false) && session.translationModelReady)
            chat.configureTranslation("zh", false)
            chat.enableTranslation(true)
            chat.editManual("hello", false)
            check(chat.translate && chat.send(Delivery.POST))
        }

        fun checkUnavailableExtension(manifest: ExtensionManifest) {
            val id = manifest.id
            val reason = "请在应用内管理扩展和相关任务。"
            val offline = request("state", JSONObject().put("full", true)).getJSONObject("offline")
            check(offline.getBoolean("mtExtension") && !offline.getBoolean("mtCloud"))
            check(session.extensions.put(ExtensionRecord(manifest.copy(runtimes = setOf(ExtensionRuntime.CLOUD)))))
            check(request("state", JSONObject().put("full", true)).getJSONObject("offline").getBoolean("mtCloud"))
            request("post", text("blocked-extension-post"), reason)
            request("configureTranslation", target().put("language", "en").put("showOriginal", false), reason)
            request("manualOptions", options(live = true, translate = true), reason)
            session.extensions.updateStatus(id, ExtensionStatus.DISABLED)
            check(!session.translationModelReady && routes.translation == null)
            session.extensions.remove(id)
            check(!session.translationModelReady && !routes.local(false) && routes.translation == null)
            request("post", text("blocked-missing-extension"), reason)
            check(routes.select(false, null))
            check(routes.local(false) && !session.extensionRoutes.hasSelection)
            account.checkPrivate(JSONObject())
        }

        fun pairingPrivacy() {
            val monitor = session.monitor
            val before = request("state")
            val ticket = before.getJSONObject("adb").getString("ticket")
            val locked = "请先在手机上完成设备选择或配对。"
            request("findPaired", JSONObject().put("ticket", ticket))
            monitor.setup.open()
            try {
                val status = request("state").getJSONObject("adb")
                check(status.getBoolean("locked") && !status.getBoolean("finding") && status.getJSONArray("devices").length() == 0)
                check(status.keys().asSequence().toSet() ==
                    setOf("ticket", "locked", "encrypted", "finding", "searching", "failed", "devices"))
                for (action in listOf("connect", "disconnect", "findPaired", "connectPaired")) {
                    request(action, JSONObject().put("ticket", ticket).put("host", LOCAL_OSC_HOST).put("adbPort", 5555), locked)
                }
                check(monitor.setup.active && !monitor.running && before.getString("host") == monitor.host &&
                    before.getString("adbPort") == monitor.port)
            } finally { monitor.setup.close() }
            monitor.editAddress(host = LOCAL_OSC_HOST)
            request("connect", JSONObject().put("ticket", ticket).put("host", LOCAL_OSC_HOST).put("adbPort", 5555),
                "头显连接已变化，请重新确认。")
            check(!monitor.running)
            monitor.editAddress(host = before.getString("host"))
        }

        fun runtimeControls() {
            check(!session.webModelControl)
            val library = session.components
            val engines = library.runtimes.filter { it.files.first().engine != null }
            check(engines.isNotEmpty())
            for (runtime in engines) {
                // No active transfers in this fixture. Pause is safe even with a broken guard.
                request("pause", JSONObject().put("runtime", runtime.id), NO_GRANT)
            }
            val archive = library.engineArchive
            val state = request("state", JSONObject().put("full", true))
            if (archive != null && archive.url == null) {
                val info = state.getJSONObject("engineArchive")
                check(info.keys().asSequence().toSet() == setOf("name", "bytes"))
                check(info.getString("name") == archive.name && info.getLong("bytes") == archive.bytes)
                session.webModelControl = true
                try {
                    for (id in library.missingEngines(engines.map { it.id })) {
                        request("download", JSONObject().put("runtime", id), "请在手机的模型中心导入与当前版本匹配的运行库 ZIP。")
                    }
                    check(library.requested.isEmpty())
                } finally { session.webModelControl = false }
            } else check(!state.has("engineArchive"))
        }

        fun cloudControls() {
            check(!routes.online && !session.webModelControl)
            val previous = state(asr = false, mt = false)
            check(routes.select(true, profile))
            state(asr = true, mt = false)
            request("captionPreferences", preferences(previous), PHONE_ONLY)
            // Online ASR alone must not lock settings for local manual translation.
            request("configureTranslation", target().put("language", "ko").put("showOriginal", false))
            check(chat.translationLanguage == "ko")
            check(routes.select(false, profile))
            // A preference for the next run works with either route, without starting a task.
            fun mic(from: Boolean, to: Boolean) = JSONObject().put("previous", from).put("enabled", to)
            request("followGameMic", mic(false, true))
            check(session.followGameMic && session.voice == null)
            request("followGameMic", mic(false, false), "字幕设置已变化，请确认后重试。")
            check(session.followGameMic)
            request("followGameMic", mic(true, false))
            check(!session.followGameMic && session.voice == null)
            for (language in listOf("zh", "en", "ja", "ko")) state(asr = true, mt = true, language = language)
            for (granted in listOf(false, true)) {
                session.webModelControl = granted
                val reason = if (granted) PHONE_ONLY else NO_GRANT
                val backend = session.speechBackend
                request("speechBackend", JSONObject().put("previous", backend.name).put("backend", backend.name), reason)
                for (speech in listOf(false, true)) {
                    request("autoWarm", JSONObject().put("speech", speech), reason)
                    val id = if (speech) backend.component else session.offline.textModel.component
                    val device = if (speech && backend.qnn) "NPU" else "CPU"
                    request("selectModel", JSONObject().put("offline", id).put("device", device), reason)
                    request("warmModel", JSONObject().put("speech", speech).put("previous", backend.name), reason)
                }
                request("captionPreferences", preferences(previous), PHONE_ONLY)
                request("configureTranslation", target().put("language", "ja").put("showOriginal", true), PHONE_ONLY)
                request("manualOptions", options(live = false, translate = true), PHONE_ONLY)
                request("manualOptions", options(live = true, translate = true), PHONE_ONLY)
                check(!chat.translate && !chat.live && !chat.showOriginal && chat.translationLanguage == "ko")
                check(session.captionOptions == TranslationOptions() && routes.speech == profile && routes.translation == profile)
            }
            for (action in listOf("startCaptions", "startDictation")) request(action, target(), "不支持的操作。")
            check(session.voice == null && session.dictation == null)
            check(routes.select(true, null))
            state(asr = false, mt = true)
            request("captionPreferences", preferences(previous), PHONE_ONLY)
        }

        fun webLive() {
            // A real browser lease for publishing originals cannot authorize online translation.
            request("manualOptions", options(live = true, translate = false))
            check(chat.liveWeb && chat.ownsWebLive(TICKET))
            chat.enableTranslation(true)
            check(chat.translate && chat.liveWeb)
            request("edit", text("blocked-web-live").put("realtime", true).put("liveTicket", TICKET), PHONE_ONLY)
            request("post", text("blocked-web-post"), PHONE_ONLY)
            request("stopWebLive", JSONObject().put("liveTicket", TICKET).put("liveEpoch", chat.webLiveEpoch))
            check(!chat.live && !chat.ownsWebLive(TICKET))
        }

        fun phoneLive() {
            // The phone alone opted into cloud translation. A web edit may save a draft, never submit it.
            check(chat.translate && chat.input.plain.isEmpty())
            request("post", text("blocked-post"), PHONE_ONLY)
            check(chat.input.plain.isEmpty() && !chat.locked)
            chat.setLive(true)
            check(chat.live && !chat.liveWeb)
            request("edit", text("saved-draft"))
            val revision = chat.revision
            request("edit", text("blocked-live").put("realtime", true).put("liveTicket", TICKET), PHONE_ONLY)
            request("post", text("blocked-live-post"), PHONE_ONLY)
            for (action in listOf("draft", "repeat")) {
                request(action, text("blocked-original"), "草稿和广播需要单页原文，请先关闭实时显示和翻译。")
            }
            check(chat.revision == revision && chat.input.plain == "saved-draft" && chat.history.isEmpty())
        }

        fun stopAndSendOriginal() {
            check(chat.live && !chat.liveWeb && chat.livePreview.isEmpty() && !chat.locked)
            request("manualOptions", options(live = false, translate = true, split = !chat.split), PHONE_ONLY)
            check(chat.live)
            request("manualOptions", options(live = false, translate = true))
            check(!chat.live && chat.translate && chat.input.plain == "saved-draft")
            request("post", text("still-blocked"), PHONE_ONLY)
            request("manualOptions", options(live = false, translate = false))
            check(!chat.translate && routes.translation == profile)
            request("post", text(ORIGINAL))
        }

        fun returnToLocal() {
            check(chat.history.single().text == ORIGINAL && chat.input.plain.isEmpty())
            check(routes.select(false, null))
            val previous = state(asr = false, mt = false)
            request("configureTranslation", target().put("language", "ja").put("showOriginal", true))
            request("captionPreferences", preferences(previous))
            check(chat.translationLanguage == "ja" && chat.showOriginal && session.captionOptions == captions)
            check(!routes.online && routes.accounts.hasKey(profile))
            session.webModelControl = true
            for (speech in listOf(true, false)) {
                val model = if (speech) session.speechBackend.name else session.offline.textModel.component
                fun toggle(value: Boolean) = JSONObject().put("speech", speech).put("model", model)
                    .put("previous", !value).put("enabled", value)
                request("autoWarm", toggle(true))
                check(session.offline.autoWarm(speech))
                request("warmModel", toggle(false).put("model", "old"), "组件正在使用或状态已变化，请刷新后重试。")
                request("warmModel", toggle(true), "组件正在使用或状态已变化，请刷新后重试。")
                request("autoWarm", toggle(true), "组件正在使用或状态已变化，请刷新后重试。")
                request("autoWarm", toggle(false).put("model", "old"), "组件正在使用或状态已变化，请刷新后重试。")
                request("autoWarm", toggle(false))
                check(!session.offline.autoWarm(speech))
            }
            session.webModelControl = false
        }
    }
}
