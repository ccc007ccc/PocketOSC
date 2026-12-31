package io.pocketosc

import android.app.Instrumentation
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import io.pocketosc.online.*
import io.pocketosc.translation.AudioSegment
import io.pocketosc.translation.AudioSource
import io.pocketosc.translation.Segmenter
import io.pocketosc.translation.TranslationLine
import io.pocketosc.translation.TranslationOptions
import io.pocketosc.translation.VoiceTranslation
import io.pocketosc.ui.GlassKit
import io.pocketosc.ui.ToolboxTheme
import io.pocketosc.ui.models.OnlineAccounts
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URL
import java.security.KeyStore
import java.security.cert.Certificate
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection

/** Isolated account UI and actual Android Keystore. No socket, microphone, screen capture or clipboard. */
internal object OnlineChecks {
    /** Run in two separate instrumentation processes with a force-stop between them. */
    @JvmStatic fun routeRestart(test: Instrumentation, phase: String) = runBlocking {
        val app = test.targetContext.applicationContext as android.app.Application
        check(app.packageName == "io.pocketosc.check" && phase in listOf("save", "verify"))
        val id = UUID.nameUUIDFromBytes("PocketOSC route restart fixture".toByteArray())
        val name = "route-restart-$id"
        val accounts = OnlineModels(androidOnlineVault(app, id), OnlineHttp { error("Unexpected online request") })
        val speech = OnlineProfile(OnlineProvider.DASHSCOPE)
        val text = OnlineProfile(OnlineProvider.CUSTOM, "https://restart.example/v1", "fixture-mt")
        var keep = false
        try {
            if (phase == "save") {
                accounts.save(speech, TEST_SECOND)
                accounts.save(text, TEST_CUSTOM)
            }
            withContext(Dispatchers.Main) {
                val session = PocketSession(app, name, accounts)
                try {
                    val routes = session.routes
                    if (phase == "save") {
                        check(!routes.online && routes.select(true, speech) && routes.select(false, text))
                        session.stopAll()
                        keep = true
                    } else {
                        check(routes.speech == speech && routes.translation == text)
                        check(session.speechReady && session.captionPack().isEmpty())
                        check(!session.offline.canWarm(true) && !session.offline.canWarm(false))
                        check(session.voice == null && session.dictation == null && !session.ongoing)
                        check(!session.chat.translate && !session.chat.live && !session.webModelControl)
                        accounts.save(text.copy(translationModel = "updated"), invalidate = routes::accountChanged)
                        check(routes.speech == speech && routes.translation == null)
                        check(OnlineModels(androidOnlineVault(app, id)).selected == SelectedProviders(speech.provider))
                        routes.clear()
                        check(OnlineModels(androidOnlineVault(app, id)).selected == SelectedProviders())
                    }
                } finally { session.close() }
            }
        } finally {
            if (!keep) {
                accounts.deleteKey(speech.provider)
                accounts.deleteKey(text.provider)
                app.deleteSharedPreferences("online-models.instrumentation.$id")
                app.deleteSharedPreferences(name)
            }
        }
        Unit
    }

    @JvmStatic fun run(test: Instrumentation) {
        val context = test.targetContext
        check(context.packageName == "io.pocketosc.check")
        if ((test as? DeviceChecks)?.usesFixtureWindow() != true) {
            check(!context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) { "Unlock the check device" }
        }
        val id = UUID.randomUUID()
        val suffix = ".instrumentation.$id"
        val prefsName = "online-models$suffix"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fun alias(provider: OnlineProvider) = "io.pocketosc.online.v1$suffix.${provider.name}"
        val custom = OnlineProfile(OnlineProvider.CUSTOM, "https://fixture.example/v1",
            "fixture-text", "fixture-asr", SpeechApi.TRANSCRIPTIONS)
        val second = OnlineProfile(OnlineProvider.DASHSCOPE, translationModel = "qwen-mt-flash")
        val calls = AtomicInteger()
        val fake = OnlineHttp { url ->
            calls.incrementAndGet()
            SyntheticConnection(url)
        }
        fun reopen() = OnlineModels(androidOnlineVault(context, id), fake)
        check(prefs.all.isEmpty() && OnlineProvider.entries.none { store.containsAlias(alias(it)) })
        try {
            runBlocking {
                val models = reopen()
                check(!models.hasKey(custom))
                models.save(custom, TEST_CUSTOM)
                models.save(second, TEST_SECOND)
                check(calls.get() == 0)
                for (profile in listOf(custom, second)) {
                    val name = alias(profile.provider)
                    check(store.containsAlias(name) && store.getKey(name, null).encoded == null)
                    check(models.profile(profile.provider) == profile && models.hasKey(profile))
                }
                check(prefs.all.values.none { it.toString().contains(TEST_CUSTOM) || it.toString().contains(TEST_SECOND) })
                val restored = reopen()
                val catalog = restored.listModels(custom)
                check(catalog[false] == listOf("fixture-asr", "fixture-text-v2") && catalog[true] == catalog[false])
                val firstText = TranslationLine("zh", "你好")
                val translated = restored.translator(custom).translate(firstText, "en")
                check(translated == "Hello")
                check(restored.translator(second).translate(firstText, "en") == "Hello")
                val segment = AudioSegment(1, 1, 0, 20, ShortArray(320), 0, AudioSegment.End.SILENCE)
                check(restored.recognizer(custom).recognize(segment) == firstText)
                check(restored.recognizer(second).recognize(segment) == firstText)
                checkRecovery(context, id, custom)
                val changed = custom.copy(baseUrl = "https://another.example/v1")
                check(!restored.hasKey(changed))
                expect(OnlineError.KEY_REQUIRED) { restored.listModels(changed) }
                expect(OnlineError.KEY_REQUIRED) { restored.save(changed) }

                // Even a transplanted record cannot authorize a different endpoint.
                val field = custom.provider.name
                val record = checkNotNull(prefs.getString(field, null))
                check(prefs.edit().putString(field, JSONObject(record).put("baseUrl", changed.baseUrl).toString()).commit())
                expect(OnlineError.STORAGE) { reopen().listModels(changed) }
                check(prefs.edit().putString(field, record).commit())
                check(calls.get() == 5)
                restored.deleteKey(second.provider)
                check(!store.containsAlias(alias(second.provider)))
                check(restored.hasKey(custom))
            }
            val models = reopen()
            val existing = models.translator(custom)
            editAccount(test, models)
            check(calls.get() == 6) { "Unexpected transport activity while editing" }
            check(!store.containsAlias(alias(custom.provider)) && !models.hasKey(custom))
            check(models.profile(custom.provider).translationModel == "fixture-text-v2")
            runBlocking {
                expect(OnlineError.KEY_REQUIRED) { existing.translate(TranslationLine("zh", "你好"), "en") }
            }
            check(calls.get() == 6)
        } finally {
            try {
                for (provider in OnlineProvider.entries) {
                    val name = alias(provider)
                    if (store.containsAlias(name)) store.deleteEntry(name)
                }
            } finally {
                context.deleteSharedPreferences(prefsName)
            }
        }
    }

    const val TEST_CUSTOM = "synthetic-device-only-custom"
    const val TEST_SECOND = "synthetic-device-only-second"

    private suspend fun expect(reason: OnlineError, block: suspend () -> Unit) {
        try {
            block()
            error("Expected $reason")
        } catch (e: OnlineException) {
            check(e.reason == reason && e.cause == null && e.message == reason.name)
        }
    }

    /** Real speech and translation adapters, synthetic input and responses. No recording or OSC. */
    private suspend fun checkRecovery(context: Context, id: UUID, profile: OnlineProfile) = withContext(Dispatchers.Main) {
        val speech = AtomicInteger()
        val translation = AtomicInteger()
        val models = OnlineModels(androidOnlineVault(context, id), OnlineHttp { url ->
            val status = when (url.path) {
                "/v1/audio/transcriptions" -> if (speech.incrementAndGet() == 1) 504 else 200
                "/v1/chat/completions" -> if (translation.incrementAndGet() <= 3) 503 else 200
                else -> error("Unexpected model route")
            }
            SyntheticConnection(url, status)
        })
        val frames = AtomicInteger()
        val source = AudioSource {
            SystemClock.sleep(Segmenter.FRAME_MS.toLong())
            val index = frames.getAndIncrement()
            ShortArray(Segmenter.FRAME_SAMPLES) { if (index in 2..12 || index in 140..150) 1500 else 0 }
        }
        val sent = mutableListOf<String>()
        var alerts = 0
        val caption = VoiceTranslation(this, source, models.recognizer(profile), models.translator(profile),
            TranslationOptions(), onlineSpeech = true, onlineText = true, onOnlineError = { alerts++ },
            onCaption = { _, _, pages -> sent.addAll(pages) }, onFailure = { error(it) })
        try {
            caption.start()
            withTimeout(8_000) { while (sent.isEmpty()) delay(20) }
            check(sent == listOf("Hello") && caption.captureReady)
            check(speech.get() == 3 && translation.get() == 4 && alerts == 2)
        } finally { caption.stop() }
        val played = withContext(Dispatchers.IO) { OnlineChime.playOnce(gain = 0f) }
        check(played == OnlineChime.ding().size) { "Short cue played $played frames" }
    }

    open class SyntheticConnection(url: URL, private val code: Int = 200) : HttpsURLConnection(url) {
        private val body = ByteArrayOutputStream()
        private var authorized = false
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "synthetic"
        override fun getServerCertificates() = emptyArray<Certificate>()
        override fun getLocalCertificates() = emptyArray<Certificate>()
        override fun getOutputStream() = body
        override fun getContentLengthLong() = -1L
        override fun setRequestProperty(name: String, value: String) {
            if (name == "Authorization") {
                val expected = when (url.host) {
                    "fixture.example" -> TEST_CUSTOM
                    "dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com", "api.siliconflow.cn",
                    "api.openai.com", "api.deepseek.com", "api.moonshot.cn", "open.bigmodel.cn",
                    "api.groq.com", "openrouter.ai" -> TEST_SECOND
                    else -> error("Unexpected fixture host")
                }
                authorized = value == "Bearer $expected"
            } else super.setRequestProperty(name, value)
        }

        override fun getResponseCode(): Int {
            check(authorized && !instanceFollowRedirects && !useCaches)
            return code
        }

        override fun getInputStream(): InputStream {
            val payload = body.toString("UTF-8")
            check(TEST_CUSTOM !in payload && TEST_SECOND !in payload)
            val response = when (url.path) {
                "/v1/models" -> {
                    check(requestMethod == "GET" && body.size() == 0)
                    """{"data":[{"id":"fixture-text-v2"},{"id":"fixture-asr"}]}"""
                }
                "/v1/audio/transcriptions" -> {
                    check(requestMethod == "POST" && "filename=\"speech.wav\"" in payload && "RIFF" in payload)
                    """{"text":"你好","languages":[{"code":"zh"}]}"""
                }
                "/v1/chat/completions", "/compatible-mode/v1/chat/completions" -> {
                    check(requestMethod == "POST")
                    val input = JSONObject(payload)
                    val messages = input.getJSONArray("messages")
                    when (input.getString("model")) {
                        "qwen3-asr-flash" -> {
                            val data = messages.getJSONObject(0).getJSONArray("content").getJSONObject(0)
                                .getJSONObject("input_audio").getString("data")
                            check(data.startsWith("data:audio/wav;base64,UklG"))
                            """{"choices":[{"message":{"annotations":[{"language":"zh"}],"content":"你好"}}]}"""
                        }
                        "qwen-mt-flash" -> {
                            check(messages.length() == 1 && input.getJSONObject("translation_options")
                                .getString("target_lang") == "English")
                            """{"choices":[{"message":{"content":"Hello"}}]}"""
                        }
                        else -> {
                            check(messages.length() == 2 && messages.getJSONObject(1).getString("content") == "你好")
                            """{"choices":[{"finish_reason":"stop","message":{"content":"Hello","reasoning_content":"ignore"}}]}"""
                        }
                    }
                }
                else -> error("Unexpected fixture path")
            }
            return response.byteInputStream()
        }
    }

    private fun editAccount(test: Instrumentation, models: OnlineModels) {
        val activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val changed = AtomicInteger()
        val shown = mutableStateOf(true)
        val enabled = mutableStateOf(false)
        try {
            test.runOnMainSync {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                activity.setContent {
                    ToolboxTheme(activity) {
                        val panel: @Composable () -> Unit = {
                            if (shown.value) OnlineAccounts(models, enabled.value, { provider ->
                                check(provider == OnlineProvider.CUSTOM)
                                changed.incrementAndGet()
                            }, { shown.value = false })
                        }
                        if (Build.VERSION.SDK_INT >= 31) GlassKit.Host(body = {
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
                        }) { panel() } else panel()
                    }
                }
            }
            val automation = test.uiAutomation
            fun root(): AccessibilityNodeInfo? {
                if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
                return automation.fixtureRoot(activity)
            }
            fun await(step: String, condition: () -> Boolean) {
                val deadline = SystemClock.uptimeMillis() + 8_000
                while (true) {
                    // The pop-up may detach between reading the window root and traversing its children.
                    try {
                        if (condition()) return
                    } catch (e: IllegalStateException) {
                        if (e.message?.contains("not sealed") != true) throw e
                    }
                    check(SystemClock.uptimeMillis() < deadline) { "Online account check timed out at $step" }
                    SystemClock.sleep(50)
                }
            }
            fun find(node: AccessibilityNodeInfo?, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
                if (node == null || node.packageName != activity.packageName) return null
                if (node.isVisibleToUser && matches(node)) return node
                for (index in 0 until node.childCount) find(node.getChild(index), matches)?.let { return it }
                return null
            }
            fun button(label: String, exact: Boolean = false): AccessibilityNodeInfo? {
                val tree = root()
                var node = find(tree) { it.text?.toString() == label || it.contentDescription?.toString() == label }
                    ?: if (exact) null else find(tree) { it.text?.startsWith(label) == true }
                while (node != null && !node.isClickable) node = node.parent
                return node
            }
            fun click(label: String) {
                await(label) { button(label)?.let { it.isEnabled && it.performAction(AccessibilityNodeInfo.ACTION_CLICK) } == true }
            }
            fun clickResource(resource: Int) = click(activity.getString(resource))
            val custom = activity.getString(R.string.online_account_custom)
            val lookup = activity.getString(R.string.online_account_fetch)
            val delete = activity.getString(R.string.online_account_delete)
            click(custom)
            await("read only") {
                button(activity.getString(R.string.action_back)) != null && button(lookup)?.isEnabled != true
            }
            test.runOnMainSync { enabled.value = true }
            await("masked field") { find(root()) { it.isPassword && it.isEditable } != null }
            check(find(root()) {
                it.text?.contains(TEST_CUSTOM) == true || it.contentDescription?.contains(TEST_CUSTOM) == true
            } == null) { "Saved key was exposed to semantics" }
            click(lookup)
            click("fixture-text-v2")
            clickResource(R.string.action_save)
            await("saved model") { changed.get() == 1 && !models.editing && models.profile(OnlineProvider.CUSTOM).translationModel == "fixture-text-v2" }
            click(custom)
            await("editor reopened") { button(lookup)?.isEnabled == true }
            var nextScroll = 0L
            await("delete control") {
                if (button(delete) != null) true
                else {
                    if (SystemClock.uptimeMillis() >= nextScroll) {
                        find(root()) { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        nextScroll = SystemClock.uptimeMillis() + 400
                    }
                    false
                }
            }
            click(delete)
            // Do not match the underlying "Delete key" row while the alert is opening.
            await("deletion confirmation") {
                button(activity.getString(R.string.action_delete), exact = true)?.let {
                    it.isEnabled && it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } == true
            }
            await("deletion callback") { changed.get() == 2 && !models.editing && !models.hasKey(models.profile(OnlineProvider.CUSTOM)) }
            clickResource(R.string.action_close)
            await("closed") { !shown.value }
        } finally {
            test.runOnMainSync { activity.finish() }
            test.waitForIdleSync()
        }
    }
}
