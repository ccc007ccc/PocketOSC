package io.pocketosc

import android.Manifest
import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import io.pocketosc.VoiceDeviceCheck.FixtureSource
import io.pocketosc.VoiceDeviceCheck.caption
import io.pocketosc.chat.Delivery
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.online.*
import io.pocketosc.translation.Segmenter
import io.pocketosc.translation.TranslationOptions
import io.pocketosc.translation.VoiceDictation
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** One account, identical speech, two real session entry points. Only the microphone and
 * provider are simulated. An extra rejected onset must not prevent the next OSC post. */
internal object OnlineCaptionChecks {
    private const val SPEECH = "/api/v1/services/aigc/multimodal-generation/generation"
    private const val TEXT = "/compatible-mode/v1/chat/completions"

    @JvmStatic fun run(test: Instrumentation, name: String, speechModel: String, results: Bundle) = runBlocking {
        val app = test.targetContext.applicationContext as Application
        check(app.packageName == "io.pocketosc.check" && name.startsWith("pocketosc.instrumentation."))
        check(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val id = UUID.randomUUID()
        check(speechModel in listOf("qwen3-asr-flash", "qwen-audio-3.1-asr-flash"))
        val compatible = speechModel == "qwen3-asr-flash"
        val path = if (compatible) TEXT else SPEECH
        val profile = OnlineProfile(OnlineProvider.DASHSCOPE, translationModel = "qwen-mt-flash", speechModel = speechModel)
        val requests = CopyOnWriteArrayList<Pair<String, String>>()
        val durations = CopyOnWriteArrayList<Int>()
        val models = OnlineModels(androidOnlineVault(app, id), OnlineHttp { url ->
            object : OnlineChecks.SyntheticConnection(url) {
                private lateinit var model: String
                override fun getResponseCode(): Int {
                    val ok = super.getResponseCode()
                    val body = getOutputStream().toString("UTF-8")
                    requests.add(url.path to body)
                    val root = JSONObject(body)
                    model = root.getString("model")
                    check(url.path == if (model == speechModel) path else TEXT)
                    if (model != speechModel) return ok
                    val input = if (compatible) root else root.getJSONObject("input")
                    val data = input.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
                        .getJSONObject(0).getJSONObject("input_audio").getString("data")
                    val ms = (Base64.getDecoder().decode(data.substringAfter(',')).size - 44) / 32
                    durations.add(ms)
                    // A fixture threshold to distinguish the brief onset from the full sample.
                    return if (ms < 500) 400 else ok
                }
                override fun getErrorStream() = (if (compatible)
                    """{"error":{"code":"InvalidFile.AudioLengthError","message":"Audio length must be between 1s and 300s."}}"""
                else """{"code":"InvalidParameter","message":"The audio is empty"}""").byteInputStream()
                override fun getInputStream() = when {
                    model == profile.translationModel -> """{"choices":[{"message":{"content":"早上好。"}}]}"""
                    model == speechModel && compatible ->
                        """{"choices":[{"message":{"content":"Good morning.","annotations":[{"language":"en"}]}}]}"""
                    model == speechModel -> """{"output":{"text":"Good morning.","sentence":{"sentence_end":true}}}"""
                    else -> error("Unexpected model")
                }.byteInputStream()
            }
        })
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
                models.save(profile, OnlineChecks.TEST_SECOND)
                await { host.routes.editable && activity.hasWindowFocus() && !host.components.checking }
                val frame = Segmenter.FRAME_SAMPLES
                val phrase = ShortArray(frame * 50) { 1500 }
                val manual = FixtureSource(phrase)
                val recording = ui {
                    check(activity.tools === host && host.osc.target == target)
                    check(host.routes.select(true, profile) && host.routes.select(false, profile))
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
                val run = ui {
                    host.ui.page = Page.CAPTIONS
                    check(host.setCaptionOptions(TranslationOptions(listOf("zh"))))
                    host.startVoice(target, host.captionOptions, auto)
                    checkNotNull(host.voice) { host.voiceNotice }
                }
                await { run.captureReady && auto.frames.get() >= 12 }
                auto.play()
                val caption = receiver.caption(8_000)
                results.putString("speechModel", speechModel)
                results.putString("audioMs", durations.joinToString(","))
                check(caption == "早上好。") { ui { host.voiceNotice } }
                check(receiver.caption(1_000) == null)
                ui {
                    check(host.voice === run && run.captureReady && host.lastVoiceCaption == "早上好。")
                    host.stopVoice()
                }
                check(requests.map { it.first } == listOf(path, TEXT, path, path, TEXT))
                check(requests[0] == requests[3] && requests[1] == requests[4])
                check(durations.size == 3 && durations[1] < 500 && durations[0] >= 1_000)
                check(JSONObject(requests[0].second).getString("model") == profile.speechModel)
                val mt = JSONObject(requests[1].second)
                check(mt.getString("model") == profile.translationModel)
                check(mt.getJSONObject("translation_options").getString("target_lang") == "Chinese")
                results.putString("manualAndCaptionRequests", "identical")
                results.putString("shortAudioRecovery", "PASS")
                results.putInt("loopbackPosts", 2)
            } finally {
                ui { host.close(); activity.finish() }
                test.waitForIdleSync()
                models.deleteKey(profile.provider)
                app.deleteSharedPreferences(name)
                app.deleteSharedPreferences("online-models.instrumentation.$id")
            }
        }
        Unit
    }
}
