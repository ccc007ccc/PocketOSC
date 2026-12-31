package io.pocketosc.web

import android.os.SystemClock
import androidx.compose.runtime.*
import io.pocketosc.PocketSession
import io.pocketosc.translation.VoiceDictation
import io.pocketosc.translation.VoiceTranslation
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject

/** Main-thread controller for browser-owned input. The ordinary JSON API never carries audio
 * or the per-tab stream ID. Results are returned only to the tab that supplied the audio. */
internal class WebMicrophone(private val host: PocketSession, private val scope: CoroutineScope) : RemotePanel.Microphone {
    private class Take(val stream: String, val captions: Boolean, follow: Boolean, val remote: Boolean) {
        val source = BrowserAudio(requiresOpenWindow = captions && follow)
        var captionSession: VoiceTranslation? = null
        fun acknowledgement() = JSONObject().put("ok", true).also {
            if (source.requiresOpenWindow) it.put("window", captionSession?.openWindow() ?: 0L)
        }
        var dictation: VoiceDictation? = null
        var finishing = false
        var lastPoll = 0L
        var deadline = 0L
    }

    private var take by mutableStateOf<Take?>(null)
    private var watchdog: Job? = null
    private var consent = ""
    private var shown: List<Any?>? = null
    val dictating get() = take?.captions == false
    val captioning get() = take?.captions == true
    val active get() = take != null
    var allowed by mutableStateOf(false)
        private set

    fun grant(enable: Boolean) {
        if (enable == allowed || enable && !host.remote.enabled()) return
        allowed = enable
        resetConsent()
        if (!enable) stop()
    }

    val mayConfigureCaptions get() = allowed && host.webServices.selection(true, true) != null &&
        host.webServices.selection(false, true) != null

    fun serviceGrantChanged() {
        resetConsent()
        if (!host.webServices.allowed && take?.remote == true) stop()
    }

    private fun resetConsent() {
        shown = null
        consent = ""
    }

    /** An opaque revision binds confirmation to the target, formatting, engines and input policy.
     * Never expose a package path, credentials or any model configuration to create this revision. */
    fun state(secure: Boolean = true): JSONObject {
        val result = JSONObject().put("allowed", allowed).put("dictating", dictating).put("captioning", captioning)
        if (!allowed) return result
        if (!secure) return result
        val asr = host.webServices.selection(true, true)
        val mt = host.webServices.selection(false, true)
        val available = listOf(asr, mt, host.osc.target, host.captionOptions, host.followGameMic)
        if (shown != available) {
            shown = available
            consent = UUID.randomUUID().toString()
        }
        return result.put("consent", consent).put("asrLocal", asr?.remote == false).put("mtLocal", mt?.remote == false)
            .put("asrAllowed", asr != null).put("mtAllowed", mt != null)
            .put("asrReady", asr != null && host.dictationReady)
            .put("mtReady", mt != null && host.translationModelReady)
    }

    private fun error(code: String) = JSONObject().put("error", code)

    override fun dispatch(stream: String, sequence: Int, window: Long, audio: ByteArray?, command: JSONObject?): JSONObject {
        if (!allowed || !host.remote.enabled()) return error("disabled")
        val action = command?.optString("action")
        if (action == "start") return start(stream, command)
        val current = take
        if (action == "cancel") {
            if (current?.stream == stream) stop()
            // A permission request or the first POST may still be in flight when the page closes.
            else if (current == null && command.optString("consent") == consent) resetConsent()
            return JSONObject().put("stopped", true)
        }
        if (current == null || current.stream != stream) return error("ended")
        when {
            audio != null -> if (current.finishing || !current.source.accept(sequence, audio, window)) {
                stop()
                return error("interrupted")
            }
            action == "finish" && !current.captions && !current.finishing -> {
                if (!current.source.finish(command.optInt("sequence", -1))) {
                    stop()
                    return error("interrupted")
                }
                current.finishing = true
                current.deadline = SystemClock.elapsedRealtime() + 45_000
            }
            action != "result" || !current.finishing -> return error("ended")
        }
        current.lastPoll = SystemClock.elapsedRealtime()
        val dictation = current.dictation ?: return current.acknowledgement()
        val result = JSONObject()
        if (dictation.stage == VoiceDictation.Stage.FAILED || dictation.incomplete) {
            result.put("error", "recognition")
            stop()
        } else if (current.finishing && dictation.stage == VoiceDictation.Stage.COMPLETE) {
            result.put("done", true).put("text", dictation.original)
            stop()
        } else {
            result.put("partial", dictation.partial)
        }
        return result
    }

    private fun start(stream: String, command: JSONObject): JSONObject {
        if (active || host.voice != null || host.dictationBusy || host.benchmarkRunning ||
            host.chat.locked || host.chat.live || host.chat.composing) return error("busy")
        val mode = command.optString("mode")
        if (mode != "captions" && mode != "dictation") return error("invalid")
        val captions = mode == "captions"
        val policy = state()
        if (command.optString("consent") != consent) return error("changed")
        if (!host.lanGranted || !policy.optBoolean("asrReady") || captions && !policy.optBoolean("mtReady"))
            return error("models")
        if (captions) {
            if (command.optBoolean("followGameMic") != host.followGameMic) return error("changed")
            if (!command.optBoolean("confirmed") || host.osc.target.endpoint == null ||
                command.optString("address") != host.osc.target.host || command.optInt("port") != host.osc.target.port)
                return error("changed")
        }
        val remote = !policy.getBoolean("asrLocal") || captions && !policy.getBoolean("mtLocal")
        if (remote && command.opt("serviceConfirmed") != true) return error("changed")
        val current = Take(stream, captions, host.followGameMic, remote)
        resetConsent()
        take = current
        try {
            if (captions) {
                current.captionSession = host.startBrowserCaptions(current.source)
                if (current.captionSession == null) {
                    stop()
                    return error("target")
                }
            } else {
                current.dictation = host.startBrowserDictation(current.source)
            }
        } catch (_: RuntimeException) {
            stop()
            return error("models")
        }
        watchdog = scope.launch {
            while (take === current) {
                delay(400)
                val now = SystemClock.elapsedRealtime()
                val expired = if (current.finishing) now > current.deadline || now - current.lastPoll > 4_000
                    else !current.source.alive()
                if (take === current && expired) stop()
            }
        }
        host.webInputChanged()
        return if (current === take) current.acknowledgement() else error("ended")
    }

    fun captionStopped(voice: VoiceTranslation) {
        if (take?.captionSession === voice) stop()
    }

    fun stop() {
        val current = take ?: return
        take = null
        resetConsent()
        watchdog?.cancel()
        watchdog = null
        current.dictation?.cancel()
        if (current.captions && current.captionSession != null && current.captionSession === host.voice)
            host.stopVoice(stopService = false)
        current.source.close()
        host.webInputChanged()
    }
}
