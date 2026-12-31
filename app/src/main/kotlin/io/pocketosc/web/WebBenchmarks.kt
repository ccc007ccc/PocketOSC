package io.pocketosc.web

import io.pocketosc.PocketSession
import io.pocketosc.pose.PoseModels
import io.pocketosc.translation.*
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** Only installed local engines are enumerated. No active provider, camera or
 * saved model selection participates in this one-off four-round benchmark. */
internal class WebBenchmarks(private val host: PocketSession, private val scope: CoroutineScope) {
    private val offline get() = host.offline
    private val revision = WebRevision()
    private var run: Job? = null
    private var round = 0
    private var step = ""
    private var status = ""
    private var title = ""
    private var runId = ""
    private var result: JSONObject? = null
    private val photoTickets = mutableMapOf<PoseModels, String>()

    private data class Engine<T>(val model: T, val device: GgufDevice, val label: String, val selected: Boolean) {
        fun json() = JSONObject().put("label", label).put("selected", selected)
    }

    private fun recognizers() = SpeechBackend.entries.filter(offline::backendReady).flatMap { model ->
        val devices = if (model.gguf) offline.readyDevices else listOf(GgufDevice.CPU)
        devices.map { device ->
            val label = host.components.catalog[model.component].title +
                if (model.gguf) " · " + device.label else ""
            Engine(model, device, label, model == offline.speechBackend && device == offline.preferredDevice(model))
        }
    }

    private fun translators() = TextModel.entries.filter(offline::textReady).flatMap { model ->
        offline.readyDevices.map { device ->
            val label = host.components.catalog[model.component].title + " · " + device.label
            Engine(model, device, label, model == offline.textModel && device == offline.preferredDevice(model))
        }
    }

    private val blocked get() = host.offlineBenchmarkBlocked || host.ui.cameraOpen || run?.isActive == true

    fun state(): JSONObject {
        val asr = recognizers()
        val mt = translators()
        val pose = PoseModels.values().filter(host.models::ready)
        photoTickets.keys.retainAll(pose.toSet())
        return JSONObject().put("ticket", revision.issue(asr to mt)).put("blocked", blocked)
            .put("asr", JSONArray(asr.map { it.json() })).put("mt", JSONArray(mt.map { it.json() }))
            .put("pose", JSONArray(pose.map {
                JSONObject().put("label", it.label).put("ticket", photoTickets.getOrPut(it) { UUID.randomUUID().toString() })
            }))
            .put("running", run?.isActive == true).put("id", runId).put("status", status)
            .put("step", step).put("round", round).put("rounds", OFFLINE_BENCHMARK_ROUNDS)
            .put("title", title).put("result", result)
    }

    private fun BenchmarkTimings.json() = JSONObject().put("rounds", JSONArray(roundsMs))
        .put("first", firstMs).put("median", repeatMedianMs).put("max", repeatMaxMs)

    fun request(q: JSONObject): String? {
        if (q.opt("op") == "cancel") {
            if (run?.isActive != true || q.opt("id") != runId) return WEB_REVIEW
            run?.cancel()
            return null
        }
        if (blocked) return WEB_MODEL_UNAVAILABLE
        val asr = recognizers()
        val mt = translators()
        if (q.opt("op") != "start" || q.opt("ticket") != revision.issue(asr to mt)) return WEB_REVIEW
        val a = q.opt("asr") as? Int ?: return WEB_REVIEW
        val m = q.opt("mt") as? Int ?: return WEB_REVIEW
        if (a !in -1 until asr.size || m !in -1 until mt.size || a == -1 && m == -1) return WEB_REVIEW
        val speech = asr.getOrNull(a)
        val text = mt.getOrNull(m)
        val selection = BenchmarkSelection(speech?.model, text?.model,
            speech?.device ?: GgufDevice.CPU, text?.device ?: GgufDevice.CPU)
        start(listOfNotNull(speech?.label, text?.label).joinToString(" → ")) {
            val data = offline.benchmarkOfflineModels(selection) {
                round = it.round
                step = it.step.name
            }
            JSONObject().put("total", data.total.json()).put("asr", data.recognition?.json())
                .put("mt", data.translation?.json()).put("asrDevice", data.recognitionDevice)
                .put("mtDevice", data.translationDevice).put("audioMs", data.audioMs)
        }
        return null
    }

    fun photo(ticket: String, jpeg: ByteArray): Boolean {
        val model = photoTickets.entries.singleOrNull { it.value == ticket }?.key ?: return false
        if (blocked || !host.models.ready(model) || !host.webModelControl) return false
        // The HTTP worker clears the original request buffer on return.
        val copy = jpeg.copyOf()
        start(model.label) {
            val data = host.benchmarkTracking(model, copy) { step = "POSE"; round = it }
            JSONObject().put("total", data.timing.json()).put("joints", data.joints)
                .put("width", data.width).put("height", data.height)
        }.invokeOnCompletion { copy.fill(0) }
        return true
    }

    private fun start(label: String, work: suspend () -> JSONObject): Job {
        revision.clear()
        photoTickets.clear()
        val id = UUID.randomUUID().toString()
        runId = id
        title = label
        round = 0
        step = ""
        status = ""
        result = null
        return scope.launch(start = CoroutineStart.LAZY) {
            try {
                val completed = work()
                ensureActive()
                if (id == runId) result = completed
            } catch (cancel: CancellationException) {
                if (id == runId) status = "cancelled"
                throw cancel
            } catch (_: Exception) {
                if (id == runId) status = "failed"
            }
        }.also { run = it; it.start() }
    }

    fun close() {
        runId = ""
        run?.cancel()
        run = null
        revision.clear()
        photoTickets.clear()
        status = ""
        title = ""
        result = null
        round = 0
        step = ""
    }
}
