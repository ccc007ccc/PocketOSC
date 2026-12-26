package io.pocketfbt

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.*
import androidx.core.content.edit
import io.pocketfbt.pose.PoseModels
import io.pocketfbt.solve.PoseSolver.Smoothing
import kotlinx.coroutines.*
import org.json.JSONObject
import java.lang.ref.WeakReference

/** One main-thread session shared by the phone, notification and approved Wi-Fi controller. */
internal class PocketSession private constructor(private val app: Application, val name: String) {
    companion object {
        var current: PocketSession? = null
            private set
        @JvmStatic fun get(context: Context, name: String): PocketSession {
            current?.let {
                if (it.name == name) return it
                it.stopAll()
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
    val monitor = QuestMonitor(app, prefs, scope, osc.target.host, ::connectionChanged)
    val chat = ChatSession(prefs, scope, monitor, osc, changed = ::updateService)
    var webInfo by mutableStateOf("")
        private set
    var peer by mutableStateOf("")
        private set
    var approved by mutableStateOf(false)
        private set
    var serviceError by mutableStateOf("")
    private var activity = WeakReference<MainActivity>(null)
    val screen get() = activity.get()
    val remote = RemotePanel(app, ::onWebChanged, ::request)
    val ongoing get() = monitor.running || remote.enabled() || chat.publishing
    private var lastStatus = 0
    private var stopping = false

    fun attach(owner: MainActivity) { activity = WeakReference(owner) }
    fun detach(owner: MainActivity) {
        if (screen === owner) activity.clear()
        monitor.save()
        saveTracking()
    }

    fun saveTracking() = prefs.edit {
        putString("height", ui.height)
        putString("trackingPoints", ui.points.toString())
        putString("model", ui.model.name)
        putString("smoothing", ui.profile.name)
    }

    fun setTarget(target: OscTarget): Boolean {
        if (ui.active || chat.locked) return false
        osc.save(target)
        chat.stop()
        if (!monitor.running && monitor.host.isEmpty()) monitor.host = target.host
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
            approved = false
        }
        updateService()
    }

    fun allowPeer() { if (peer.isNotEmpty()) approved = true }

    private fun request(client: String, request: JSONObject): JSONObject {
        if (peer.isEmpty()) peer = client
        require(client == peer)
        if (!approved) return JSONObject().put("pending", true)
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
        components.pauseAll()
        chat.stop()
        monitor.stop()
        remote.close()
        screen?.closeCamera()
        stopping = false
        updateService()
    }
}
