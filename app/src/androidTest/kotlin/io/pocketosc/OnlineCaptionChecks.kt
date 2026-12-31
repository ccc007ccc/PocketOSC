package io.pocketosc

import android.Manifest
import android.app.Application
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import io.pocketosc.VoiceDeviceCheck.FixtureSource
import io.pocketosc.VoiceDeviceCheck.caption
import io.pocketosc.VoiceDeviceCheck.captionLock
import io.pocketosc.chat.Delivery
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.online.*
import io.pocketosc.translation.AndroidInputState
import io.pocketosc.translation.AudioSource
import io.pocketosc.translation.Segmenter
import io.pocketosc.translation.TranslationOptions
import io.pocketosc.translation.VoiceDictation
import io.pocketosc.web.webRequest
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Same input and session, two real entry points. The microphone and HTTPS are fixtures.
 * Encode the expected wire formats independently of the production request builders. */
internal object OnlineCaptionChecks {
    private const val NATIVE = "/api/v1/services/aigc/multimodal-generation/generation"
    private const val CUSTOM = "https://fixture.example/v1"

    private class Scenario(val mode: String) {
        val pico = mode == "pico"
        val quest = mode == "quest"
        val speech = when (mode) {
            "pico", "quest" -> OnlineProfile(OnlineProvider.DASHSCOPE, translationModel = "qwen-mt-flash",
                speechModel = "qwen-audio-3.1-asr-flash")
            "qwen3-asr-flash", "qwen-audio-3.0-asr-flash", "qwen-audio-3.1-asr-flash", "qwen-audio-4-asr" ->
                OnlineProfile(OnlineProvider.DASHSCOPE, translationModel = "qwen-mt-flash", speechModel = mode)
            "CUSTOM", "CUSTOM_QWEN" -> OnlineProfile(OnlineProvider.CUSTOM, CUSTOM, "fixture-text", "fixture-speech",
                if (mode == "CUSTOM") SpeechApi.TRANSCRIPTIONS else SpeechApi.QWEN_ASR)
            "MOONSHOT" -> OnlineProfile(OnlineProvider.CUSTOM, CUSTOM, "", "fixture-speech", SpeechApi.TRANSCRIPTIONS)
            "ROUTER_ALIAS" -> OnlineProfile(OnlineProvider.OPENROUTER, translationModel = "~openai/gpt-sol-latest")
            else -> OnlineProfile(OnlineProvider.valueOf(mode))
        }
        val text = if (mode == "MOONSHOT") OnlineProfile(OnlineProvider.MOONSHOT) else speech
        val accounts = listOf(speech, text).distinct()
        private val native = speech.speechModel.startsWith("qwen-audio-")
        private val router = speech.provider == OnlineProvider.OPENROUTER
        private val fixed = speech.provider == OnlineProvider.DEEPSEEK
        private val qwen = speech.speechApi == SpeechApi.QWEN_ASR
        val speechUrl = when {
            native -> "https://dashscope.aliyuncs.com$NATIVE"
            qwen -> speech.baseUrl + "/chat/completions"
            fixed -> "https://api.deepseek.com/v1/tools/asr"
            else -> speech.baseUrl + "/audio/transcriptions"
        }
        val textUrl = text.baseUrl + "/chat/completions"
        val requests = CopyOnWriteArrayList<Pair<String, String>>()
        val durations = CopyOnWriteArrayList<Int>()

        private fun multipart(body: String, type: String): String {
            check(type.startsWith("multipart/form-data; boundary="))
            val boundary = type.substringAfter("boundary=")
            check(body.startsWith("--$boundary\r\n") && body.endsWith("\r\n--$boundary--\r\n"))
            val part = "name=\"model\"\r\n\r\n"
            if (fixed) check(part !in body)
            else check(part + speech.speechModel + "\r\n" in body)
            val wav = body.substringAfter("name=\"file\"; filename=\"speech.wav\"\r\nContent-Type: audio/wav\r\n\r\n", "")
                .substringBeforeLast("\r\n--$boundary--")
            check(wav.startsWith("RIFF"))
            return wav
        }

        val http = OnlineHttp { url ->
            object : OnlineChecks.SyntheticConnection(url) {
                private var translation = false
                private var short = false
                override fun getResponseCode(): Int {
                    val ok = super.getResponseCode()
                    check(requestMethod == "POST" && url.toString() in setOf(speechUrl, textUrl))
                    val type = getRequestProperty("Content-Type")
                    val bytes = getOutputStream().toByteArray()
                    val json = type.startsWith("application/json")
                    val body = bytes.toString(if (json) Charsets.UTF_8 else Charsets.ISO_8859_1)
                    check(OnlineChecks.TEST_CUSTOM !in body && OnlineChecks.TEST_SECOND !in body)
                    val root = if (json) JSONObject(body) else null
                    translation = root?.getString("model") == text.translationModel
                    if (translation) {
                        check(url.toString() == textUrl)
                        val messages = checkNotNull(root).getJSONArray("messages")
                        check(messages.getJSONObject(messages.length() - 1).getString("content") == "Good morning.")
                        if (text.translationModel == "qwen-mt-flash") {
                            check(messages.length() == 1)
                            check(root.getJSONObject("translation_options").getString("target_lang") == "Chinese")
                        } else {
                            check(messages.length() == 2)
                            check("Simplified Chinese" in messages.getJSONObject(0).getString("content"))
                        }
                        requests.add(textUrl to body)
                        return ok
                    }
                    check(url.toString() == speechUrl)
                    val wav = if (qwen || router) {
                        check(checkNotNull(root).getString("model") == speech.speechModel)
                        val input = if (native) root.getJSONObject("input") else root
                        val audio = if (router) input else input.getJSONArray("messages").getJSONObject(0)
                            .getJSONArray("content").getJSONObject(0)
                        val data = audio.getJSONObject("input_audio").getString("data")
                        check(data.startsWith("data:audio/wav;base64,") == qwen)
                        Base64.getDecoder().decode(data.substringAfter(',')).toString(Charsets.ISO_8859_1)
                    } else multipart(body, type)
                    check(wav.startsWith("RIFF") && wav.substring(8, 12) == "WAVE")
                    requests.add(speechUrl to if (json) body else body.replace(type.substringAfter("boundary="), "BOUNDARY"))
                    val ms = (wav.length - 44) / 32
                    durations.add(ms)
                    short = ms < 500 // Fixture discriminator, not a provider limit.
                    return if (short && speech.provider.dashScope) 400 else ok
                }
                override fun getErrorStream() = (if (!native)
                    """{"error":{"code":"InvalidFile.AudioLengthError","message":"Audio length must be between 1s and 300s."}}"""
                else """{"code":"InvalidParameter","message":"The audio is empty"}""").byteInputStream()
                override fun getInputStream(): java.io.InputStream {
                    val words = if (short) "" else "Good morning."
                    return when {
                        translation -> """{"choices":[{"message":{"content":"早上好。"}}]}"""
                        speech.speechModel == "qwen-audio-4-asr" -> """{"text":"$words","sentence":{"sentence_end":true}}"""
                        native -> """{"output":{"text":"$words","sentence":{"sentence_end":true}}}"""
                        qwen -> """{"choices":[{"message":{"content":"$words","annotations":[{"language":"en"}]}}]}"""
                        speech.provider == OnlineProvider.SILICONFLOW ->
                            """{"text":"<|en|><|NEUTRAL|><|Speech|><|woitn|>$words"}"""
                        else -> """{"text":"$words"}"""
                    }.byteInputStream()
                }
            }
        }
    }

    @JvmStatic fun run(test: Instrumentation, name: String, mode: String, results: Bundle) = runBlocking {
        val app = test.targetContext.applicationContext as Application
        check(app.packageName == "io.pocketosc.check" && name.startsWith("pocketosc.instrumentation."))
        check(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val id = UUID.randomUUID()
        val scenario = Scenario(mode)
        val models = OnlineModels(androidOnlineVault(app, id), scenario.http)
        suspend fun <T> ui(action: () -> T) = withContext(Dispatchers.Main) { action() }
        suspend fun await(ready: () -> Boolean) = withTimeout(10_000) { while (!ui(ready)) delay(30) }
        val address = InetAddress.getByName(LOCAL_OSC_HOST)
        check(address.isLoopbackAddress)
        DatagramSocket(0, address).use { receiver ->
            val target = OscTarget(LOCAL_OSC_HOST, receiver.localPort)
            check(app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putBoolean("oscAutomatic", false)
                .putString("address", target.host).putString("port", target.port.toString()).commit())
            val host = ui { PocketSession.getOrCreate(name) { PocketSession(app, name, models) } }
            val activity = test.startActivitySync(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            try {
                for (profile in scenario.accounts) models.save(profile,
                    if (profile.provider == OnlineProvider.CUSTOM) OnlineChecks.TEST_CUSTOM else OnlineChecks.TEST_SECOND)
                await { host.routes.editable && activity.hasWindowFocus() && !host.components.checking }
                val frame = Segmenter.FRAME_SAMPLES
                val phrase = ShortArray(frame * 50) { 1500 }
                val manual = FixtureSource(phrase)
                val recording = ui {
                    check(activity.tools === host && host.osc.target == target)
                    if (scenario.pico) activity.deviceProfile = DeviceProfile.PICO
                    if (scenario.quest) activity.deviceProfile = DeviceProfile.QUEST
                    check(host.routes.select(true, scenario.speech) && host.routes.select(false, scenario.text))
                    host.ui.page = Page.TEXT
                    host.chat.configureTranslation("zh", false)
                    host.chat.enableTranslation(true)
                    check(host.startDictation({}, manual))
                    checkNotNull(host.dictation)
                }
                await { manual.frames.get() >= 12 }
                manual.play()
                await { recording.stable == "Good morning." }
                ui { host.finishDictation() }
                await { recording.stage == VoiceDictation.Stage.COMPLETE }
                ui {
                    check(!recording.incomplete)
                    host.chat.editManual(recording.original, composing = false)
                    host.cancelDictation()
                    check(host.chat.send(Delivery.POST))
                }
                check(receiver.caption(5_000) == "早上好。")
                results.putString("manualPost", "PASS")
                await { !host.chat.locked }
                val extra = ShortArray(frame * 3) { 1200 } + ShortArray(frame * 55)
                val auto = FixtureSource(extra + phrase)
                val silenced = AtomicBoolean()
                val missingRoute = AtomicInteger()
                val source = object : AudioSource by auto {
                    private val input = AndroidInputState(scenario.pico)
                    override val inputSilenced get() = input.waiting
                    override fun read(): ShortArray {
                        val pcm = auto.read()
                        if (auto.frames.get() % 5 == 1) {
                            val muted = silenced.get()
                            val delayed = !muted && missingRoute.get() > 0
                            check(input.update(muted, if (muted || delayed) null else 11, stalled = false))
                            if (delayed) {
                                check(input.waiting)
                                missingRoute.decrementAndGet()
                            }
                        }
                        return pcm
                    }
                }
                val run = ui {
                    host.ui.page = Page.CAPTIONS
                    check(host.setCaptionOptions(TranslationOptions(listOf("zh"))))
                    host.startVoice(target, host.captionOptions, source)
                    checkNotNull(host.voice) { host.voiceNotice }
                }
                await { run.captureReady && auto.frames.get() >= 12 }
                val ticket = ui { host.voiceTicket }
                val notifications = app.getSystemService(NotificationManager::class.java)
                fun notice() = notifications.activeNotifications.singleOrNull { it.notification.channelId == "voice_translation" }
                    ?.notification
                suspend fun verifyPower(held: Boolean) = withTimeout(4_000L) {
                    while (captionLock(test) != held) delay(100)
                }
                if (scenario.pico || scenario.quest) {
                    verifyPower(scenario.pico)
                    ui { activity.finish() }
                    await { host.screen == null && run.captureReady }
                    check(ui { host.voice === run && ticket != 0L && host.voiceTicket == ticket })
                    results.putString("background", "PASS")
                }
                if (scenario.pico) {
                    silenced.set(true)
                    await { run.inputSilenced && !run.captureReady }
                    verifyPower(false)
                    await { notice()?.extras?.getString(Notification.EXTRA_TEXT) == app.getString(R.string.cap_input_wait_hint) }
                    val state = ui { host.webRequest(JSONObject().put("action", "state")).getJSONObject("voice") }
                    check(state.getBoolean("inputSilenced") && !state.getBoolean("capturing") && state.getString("caption").isEmpty())
                    auto.play()
                    await { auto.position.get() == (extra.size + phrase.size) }
                    check(receiver.caption(500) == null && scenario.requests.size == 2)
                    // Clear the system flag three status checks before the original route returns.
                    missingRoute.set(3)
                    silenced.set(false)
                    await { !run.inputSilenced && run.captureReady }
                    check(missingRoute.get() == 0 && scenario.requests.size == 2)
                    results.putString("originalRouteResumed", "PASS")
                    verifyPower(true)
                    await { notice()?.extras?.getString(Notification.EXTRA_TEXT) == app.getString(R.string.voice_message) }
                    check(ui { host.voice === run && host.voiceTicket == ticket })
                    results.putString("systemSilenceAndResume", "PASS")
                }
                auto.play()
                val caption = receiver.caption(8_000)
                results.putString("speechModel", scenario.speech.speechModel)
                results.putString("translationModel", scenario.text.translationModel)
                results.putString("audioMs", scenario.durations.joinToString(","))
                check(caption == "早上好。") { ui { host.voiceNotice } }
                check(receiver.caption(1_000) == null)
                ui { check(host.voice === run && run.captureReady && host.lastVoiceCaption == "早上好。") }
                if (scenario.pico) {
                    checkNotNull(notice()).actions.single().actionIntent.send()
                    await { host.voice == null && notice() == null }
                    verifyPower(false)
                    results.putString("notificationStopAndPower", "PASS")
                } else ui { host.stopVoice() }
                await { auto.closes.get() == 1 }
                check(auto.opens.get() == 1 && ui { host.voiceTicket == 0L })
                val requests = scenario.requests
                check(requests.map { it.first } == listOf(scenario.speechUrl, scenario.textUrl, scenario.speechUrl,
                    scenario.speechUrl, scenario.textUrl))
                check(requests[0] == requests[3] && requests[1] == requests[4])
                val durations = scenario.durations
                check(durations.size == 3 && durations[1] < 500 && durations[0] >= 1_000)
                results.putString("manualAndCaptionRequests", "identical")
                results.putString("shortAudioRecovery", "PASS")
                results.putInt("loopbackPosts", 2)
            } finally {
                ui { host.close(); activity.finish() }
                test.waitForIdleSync()
                for (profile in scenario.accounts) models.deleteKey(profile.provider)
                app.deleteSharedPreferences(name)
                app.deleteSharedPreferences("online-models.instrumentation.$id")
            }
        }
        Unit
    }
}
