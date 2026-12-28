package io.pocketosc

import android.app.Instrumentation
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import io.pocketosc.components.Phase
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.componentId
import io.pocketosc.translation.MT_COMPONENT
import io.pocketosc.web.webEstimate
import io.pocketosc.web.webRequest
import java.io.File
import java.util.concurrent.FutureTask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Destructive only in the dedicated -PcomponentCheck package. Never opens the camera or a LAN listener. */
internal object ComponentChecks {
    /** The instrumentation worker waits here. Only the shared queue's IO dispatcher inspects files. */
    fun checkWebEstimates(session: PocketSession) = runBlocking(Dispatchers.Main) {
        val library = session.components
        val roots = listOf(session.speechBackend.component, MT_COMPONENT)
        val plan = roots.flatMap(library.catalog::plan).distinct()
        val request = JSONObject().put("action", "estimate").put("captionPack", JSONArray(roots))
        check(!session.webModelControl && session.webEstimate(request).has("error"))
        val engines = library.missingEngines(roots)
        val engineRequests = engines.map { JSONObject().put("runtime", it) }
        for (query in engineRequests) {
            check(session.webEstimate(query).has("error"))
            check(session.webRequest(query.put("action", "download")).has("error"))
        }
        session.webModelControl = true
        try {
            val quote = session.webEstimate(request)
            if (library.engineArchive?.url == null && engines.isNotEmpty()) {
                // A grant alone cannot turn a local-only runtime into a network transfer.
                val model = JSONObject().put("offline", MT_COMPONENT)
                for (query in engineRequests + listOf(model, request)) {
                    check(session.webEstimate(query).has("error"))
                    check(session.webRequest(query.put("action", "download")).has("error"))
                }
            } else {
                check(quote.getLong("download") == plan.sumOf { library.catalog[it].transferBytes })
                check(quote.getLong("required") > 0)
                check(quote.getBoolean("sufficient") == (quote.getLong("free") >= quote.getLong("required")))
                val runtimes = quote.getJSONArray("runtimes")
                check(List(runtimes.length()) { runtimes.getString(it) } == plan.filterNot { it in roots })
                val confirmed = quote.getJSONObject("plan")
                check(confirmed.length() == plan.size && plan.all { confirmed.getLong(it) == 0L })
                // The confirmation no longer covers all dependencies or the quoted partial file has been cleared.
                val download = JSONObject(request.toString()).put("action", "download")
                val missing = JSONObject(confirmed.toString()).apply { remove(plan.first()) }
                check(session.webRequest(download.put("plan", missing)).has("error"))
                for (bytes in listOf(1L, -1, 0.5, "0", JSONObject.NULL)) {
                    val invalid = JSONObject(confirmed.toString()).put(roots.first(), bytes)
                    check(session.webRequest(download.put("plan", invalid)).has("error"))
                }
            }
            val stale = JSONObject().put("captionPack", JSONArray(listOf(MT_COMPONENT)))
            check(session.webEstimate(stale).has("error"))
            check(library.requested.isEmpty() && library.disk == 0L)
        } finally {
            session.webModelControl = false
        }
        check(session.webEstimate(request).has("error"))
    }

    @JvmStatic fun run(test: Instrumentation, settings: String, results: Bundle, notifications: Boolean) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check") { "Use -PcomponentCheck for download/removal tests" }
        val prefs = app.getSharedPreferences(settings, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val activity = test.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val library = activity.tools.components
        val session = activity.tools
        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()
        fun state(id: String) = ui { library[id] }
        fun await(name: String, limit: Long = 20_000L, done: () -> Boolean) {
            val end = SystemClock.elapsedRealtime() + limit
            while (!done()) {
                check(SystemClock.elapsedRealtime() < end) { "Timed out: $name" }
                SystemClock.sleep(35)
            }
        }
        fun ready(id: String) {
            await(id, 480_000L) {
                val value = state(id)
                check(value.error.isEmpty()) { "$id $value" }
                value.ready
            }
        }
        fun request(action: String, model: PoseModels? = null, runtime: String? = null): JSONObject {
            val query = JSONObject().put("action", action).put("index", model?.ordinal ?: -1).put("runtime", runtime)
            if (action == "download" && model != null) {
                val quote = runBlocking(Dispatchers.Main) { session.webEstimate(query) }
                check(quote.getBoolean("sufficient"))
                query.put("plan", quote.getJSONObject("plan"))
            }
            return ui { session.webRequest(query) }
        }
        fun progress(step: String) = test.sendStatus(1, Bundle().apply { putString("components", step) })
        fun remove(id: String) {
            if (state(id).disk == 0L) return
            check(ui { library.remove(id) }) { "Cannot remove $id ${state(id)}" }
            await("remove $id") { state(id).phase == Phase.MISSING && state(id).disk == 0L }
        }
        fun notification() = app.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.id == 42 }?.notification
        val full = PoseModels.FULL
        val lite = PoseModels.LITE
        val fit = PoseModels.FIT1
        try {
            await("catalog") { !ui { library.checking } }
            for (model in PoseModels.values()) remove(model.componentId)
            for (runtime in library.runtimes.reversed()) remove(runtime.id)
            check(ui { library.disk == 0L && activity.models.readyMask == 0 })
            checkWebEstimates(session)
            results.putString("webEstimate", "phone grant, caption pack, storage, stale selection, revocation")
            check(request("model", lite).has("error"))
            check(request("download", runtime = "unknown").has("error"))
            check(!request("download", full).has("error"))
            check(ui { library.download(lite.componentId) })
            check(!request("pause", full).has("error"))
            check(!state(full.componentId).requested && state(lite.componentId).requested)
            check(ui { library.download(full.componentId) })
            progress("two requests share LiteRT and MediaPipe")
            if (notifications) {
                await("notification") { notification() != null }
                notification()!!.actions.single { it.title == "全部暂停" }.actionIntent.send()
                await("notification pause") { ui { library.downloadProgress() == null } &&
                    !state(full.componentId).busy && !state(lite.componentId).busy }
                results.putString("downloadAction", "pause all")
                for (model in listOf(lite, full)) if (!state(model.componentId).ready) check(ui { library.download(model.componentId) })
            }
            ui { activity.moveTaskToBack(true) }
            await("background") { ui { session.screen == null } }
            ready(lite.componentId)
            ready(full.componentId)
            check(!ui { library.backgroundLimited })
            check(request("remove", runtime = "mediapipe").has("error"))
            check(!ui { library.remove("litert") })
            check(!request("remove", full).has("error"))
            await("remove Full") { state(full.componentId).phase == Phase.MISSING }
            check(state(lite.componentId).ready && !ui { library.remove("mediapipe") })
            ui { library.download(full.componentId) }
            ready(full.componentId)
            results.putString("shared", "one runtime, two usable models, blocked removal, reinstalled Full")
            progress("shared library protection and model reinstall passed")
            check(!request("download", fit).has("error"))
            val qnn = library.catalog["qnn"]
            val large = qnn.files.maxBy { it.transferBytes }
            val stage = File(AppComponents.get(app)["qnn"].installed.path + ".pending")
            val part = File(stage, large.name + ".part")
            await("QNN part", 300_000) {
                val s = state(fit.componentId)
                check(s.error.isEmpty() && !s.ready) { s }
                part.length() > 1_000_000
            }
            check(!request("pause", fit).has("error"))
            await("QNN pause") { !state(fit.componentId).busy }
            check(part.length() in 1 until large.transferBytes && state(fit.componentId).resumable)
            results.putLong("qnnResumedAt", part.length())
            check(ui { library.download(fit.componentId) })
            ready("qnn")
            progress("QNN resumed and verified")
            await("Fit1 partial", 180_000) {
                val s = state(fit.componentId)
                check(s.error.isEmpty() && !s.ready) { s }
                s.ownBytes > 1_000_000
            }
            check(!request("cancel", fit).has("error"))
            await("cancel Fit1") { state(fit.componentId).let { it.phase == Phase.MISSING && it.ownBytes == 0L } }
            check(state("qnn").ready)
            check(!request("download", fit).has("error"))
            ready(fit.componentId)
            check(ui { activity.models.readyMask == 7 && !session.ui.cameraOpen && !session.ongoing })
            check(request("remove", runtime = "qnn").has("error"))
            AppComponents.get(app).acquire(fit.componentId).use { check(request("remove", fit).has("error")) }
            await("notification stopped") { notification() == null }
            val status = request("state")
            check(status.getJSONArray("runtimes").length() == library.runtimes.size)
            val installed = listOf(full, lite, fit).flatMap { library.catalog.plan(it.componentId) }.toSet()
            check(status.getLong("componentDisk") == installed.sumOf { library.catalog[it].installedBytes })
            results.putLong("installedBytes", status.getLong("componentDisk"))
            results.putString("components", "cancel, resume, integrity, leases, all ready in background")
        } finally {
            ui { library.pauseAll(); activity.finish() }
            test.waitForIdleSync()
            prefs.edit().clear().commit()
        }
    }
}
