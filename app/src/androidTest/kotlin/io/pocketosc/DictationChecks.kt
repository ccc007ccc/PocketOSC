package io.pocketosc

import android.Manifest
import android.app.Dialog
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import io.pocketosc.chat.CHAT_LIMIT
import io.pocketosc.chat.textProblem
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.translation.AudioSource
import io.pocketosc.translation.Segmenter
import io.pocketosc.translation.VoiceDictation
import io.pocketosc.translation.VoiceDictation.Cue
import io.pocketosc.translation.VoiceDictation.Stage
import io.pocketosc.translation.loadOfflineBenchmarkAudio
import io.pocketosc.translation.recentSpeech
import io.pocketosc.translation.voiceCaptureLock
import io.pocketosc.ui.NetworkAccess
import io.pocketosc.ui.ToolboxTheme
import io.pocketosc.ui.chat.ChatPage
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking

/** Exercise the real chat composable, capture loop, offline recognizer and UDP writer.
 * Only this activity's decor view receives touch events. No AudioRecord or system input injection. */
internal object DictationChecks {
    private const val DRAFT = "保留原稿。"
    private val marker = Regex("blue", RegexOption.IGNORE_CASE)

    @JvmStatic fun run(test: Instrumentation, settings: String, results: Bundle) {
        val context = test.targetContext
        check(context.packageName == "io.pocketosc.check" && settings.startsWith("pocketosc.instrumentation"))
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            "The normal press gesture needs the isolated app's recording permission"
        }
        val pcm = runBlocking { loadOfflineBenchmarkAudio(context) }
        val loopback = InetAddress.getByName(LOCAL_OSC_HOST)
        check(loopback.isLoopbackAddress)
        DatagramSocket(0, loopback).use { receiver ->
            val target = OscTarget(LOCAL_OSC_HOST, receiver.localPort)
            val prefs = context.getSharedPreferences(settings, Context.MODE_PRIVATE)
            check(prefs.edit().clear().putBoolean("oscAutomatic", false)
                .putString("address", target.host).putString("port", target.port.toString())
                .putBoolean("useTelemetry", false).putBoolean("sound", false).commit())
            val activity = test.startActivitySync(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val script = Script(test, activity, target, pcm, receiver)
            try {
                script.checkGestures(results)
                results.putString("dictation", "PASS")
            } finally {
                try { script.finish() } finally {
                    pcm.fill(0)
                    prefs.edit().clear().commit()
                }
            }
        }
    }

    /** Hold the first frame back so that opening a source cannot masquerade as listening. */
    private class Feed(private val pcm: ShortArray, val repetitions: Int) : AudioSource {
        val entered = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val cues = CopyOnWriteArrayList<Cue>()
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        val frames = AtomicInteger()
        val samples = AtomicInteger()
        val period = (pcm.size + Segmenter.FRAME_SAMPLES - 1) / Segmenter.FRAME_SAMPLES + 40
        val finished get() = frames.get() >= repetitions * period
        @Volatile var firstFrameMs = 0L
        @Volatile var voicedFrame: ShortArray? = null
        lateinit var recording: VoiceDictation

        override fun open() { check(opens.incrementAndGet() == 1) }

        override fun read(): ShortArray {
            val index = frames.get()
            if (index == 0) {
                entered.countDown()
                check(ready.await(10, TimeUnit.SECONDS))
            }
            SystemClock.sleep(Segmenter.FRAME_MS.toLong())
            if (index == 0) firstFrameMs = SystemClock.elapsedRealtime()
            val frame = ShortArray(Segmenter.FRAME_SAMPLES)
            val offset = index % period * frame.size
            if (index / period < repetitions && offset < pcm.size) {
                val end = minOf(offset + frame.size, pcm.size)
                pcm.copyInto(frame, startIndex = offset, endIndex = end)
                samples.addAndGet(end - offset)
            }
            if (voicedFrame == null && frame.any { it.toInt() != 0 }) voicedFrame = frame
            frames.incrementAndGet()
            return frame
        }

        override fun close() { closes.incrementAndGet() }
    }

    private class Script(
        val test: Instrumentation, val activity: MainActivity, val target: OscTarget,
        val pcm: ShortArray, val socket: DatagramSocket,
    ) {
        val tools = activity.tools
        val chat = tools.chat
        val root = activity.window.decorView
        val automation = test.uiAutomation
        val next = AtomicReference<Feed?>()
        val attempts = AtomicInteger()
        var active: Feed? = null
        var downAt = 0L
        var x = 0f
        var y = 0f

        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()

        fun await(step: String, limitMs: Long = 6_000, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + limitMs
            while (!condition()) {
                check(SystemClock.elapsedRealtime() < deadline) {
                    val state = ui { tools.dictation?.let { "${it.stage}, ${it.partial.length} units, gap=${it.incomplete}" } }
                    "Dictation timed out at $step ($state, frames=${active?.frames?.get()}, cues=${active?.cues})"
                }
                SystemClock.sleep(35)
            }
        }

        /** Read only our package's visible controls. Coordinates are translated to local decor space. */
        private fun bounds(label: Int): Rect? {
            val text = activity.getString(label)
            fun find(node: AccessibilityNodeInfo?): Rect? {
                if (node == null || node.packageName != activity.packageName) return null
                if (node.isVisibleToUser && (node.text?.toString() == text || node.contentDescription?.toString() == text)) {
                    val area = Rect().also(node::getBoundsInScreen)
                    if (!area.isEmpty) return area
                }
                for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
                return null
            }
            if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
            return find(automation.fixtureRoot(activity))
        }

        private fun visible(label: Int) = await(activity.getString(label)) { bounds(label) != null }

        private fun accessibilityAction(label: Int, click: Boolean = false) {
            val title = activity.getString(label)
            fun invoke(node: AccessibilityNodeInfo?): Boolean {
                if (node == null || node.packageName != activity.packageName) return false
                if (node.isVisibleToUser && node.isEnabled) {
                    val action = node.actionList.firstOrNull {
                        (it.id == AccessibilityNodeInfo.ACTION_CLICK) == click && it.label?.toString() == title
                    }
                    if (action != null) return node.performAction(action.id)
                }
                for (i in 0 until node.childCount) if (invoke(node.getChild(i))) return true
                return false
            }
            await("accessibility action $title") {
                if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
                invoke(automation.fixtureRoot(activity))
            }
        }

        private fun event(action: Int, upDp: Int = 0): Unit = ui {
            check(root.isShown && root.hasWindowFocus() && activity.packageName == "io.pocketosc.check")
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downAt = now
            val motion = MotionEvent.obtain(downAt, now, action, x, y - upDp * activity.resources.displayMetrics.density, 0)
            motion.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                val consumed = root.dispatchTouchEvent(motion)
                if (action == MotionEvent.ACTION_DOWN) check(consumed) { "Chat did not accept the press" }
            } finally {
                motion.recycle()
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) downAt = 0
            }
        }

        private fun down(label: Int) {
            check(downAt == 0L)
            var area: Rect? = null
            await(activity.getString(label)) {
                area = bounds(label)
                area != null
            }
            val rect = checkNotNull(area)
            ui {
                val location = IntArray(2).also(root::getLocationOnScreen)
                x = rect.exactCenterX() - location[0]
                y = rect.exactCenterY() - location[1]
                check(x in 0f..root.width.toFloat() && y in 0f..root.height.toFloat())
            }
            event(MotionEvent.ACTION_DOWN)
        }

        private fun tap(label: Int) {
            down(label)
            SystemClock.sleep(45)
            event(MotionEvent.ACTION_UP)
        }

        private fun start(feedback: (Cue) -> Unit): Boolean {
            attempts.incrementAndGet()
            val source = next.getAndSet(null) ?: return false
            check(!tools.routes.online && tools.osc.target == target && !chat.translate)
            val started = tools.startDictation(feedback = { cue ->
                source.cues.add(cue)
                feedback(cue)
            }, source = source)
            if (started) source.recording = checkNotNull(tools.dictation)
            return started
        }

        private fun hold(label: Int = R.string.chat_hold, repetitions: Int = 1): Feed {
            val source = Feed(pcm, repetitions)
            active = source
            check(next.compareAndSet(null, source))
            down(label)
            check(source.entered.await(ViewConfiguration.getLongPressTimeout() + 6_000L, TimeUnit.MILLISECONDS)) {
                "Long press did not reach the synthetic source"
            }
            visible(R.string.chat_hearing)
            check(ui {
                tools.dictation === source.recording && source.recording.stage == Stage.STARTING &&
                    source.cues.isEmpty() && source.frames.get() == 0
            }) { "Listening announced before first frame" }
            source.ready.countDown()
            await("meter and listening cue") { ui {
                tools.dictation === source.recording && source.recording.stage == Stage.RECORDING &&
                    source.recording.level > 0f && source.cues.firstOrNull() == Cue.LISTENING
            } }
            return source
        }

        private fun transcript(source: Feed) {
            await("complete synthetic phrase", 25_000) { source.finished && ui {
                val run = source.recording
                check(tools.dictation === run && run.isHeld && !run.incomplete)
                marker.findAll(run.partial).count() >= source.repetitions
            } }
        }

        private fun ended(source: Feed, last: Cue) {
            await("release or cancellation", 20_000) {
                source.closes.get() == 1 && !voiceCaptureLock.isLocked && ui { tools.dictation == null && !tools.targetLocked }
            }
            check(source.opens.get() == 1 && source.cues == listOf(Cue.LISTENING, last)) {
                "Unexpected dictation cues: ${source.cues}"
            }
            check(source.voicedFrame?.all { it.toInt() == 0 } == true)
            check(ui {
                val run = source.recording
                !run.isHeld && run.level == 0f && run.partial.isEmpty() && run.original.isEmpty() && !tools.targetLocked
            }) { "Capture was not fully cleared" }
            active = null
        }

        private fun receive(timeout: Int): String? {
            socket.soTimeout = timeout
            val packet = DatagramPacket(ByteArray(1024), 1024)
            try { socket.receive(packet) } catch (_: SocketTimeoutException) { return null }
            val fields = String(packet.data, 0, packet.length, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }
            check(packet.address == socket.localAddress && packet.length % 4 == 0 &&
                fields.size == 3 && fields[0] == "/chatbox/input" && fields[1] == ",sTF" &&
                DRAFT !in fields[2] && fields[2].isNotBlank() && textProblem(fields[2]).isEmpty()) {
                "Expected only the current synthetic utterance in a silent OSC chat packet"
            }
            return fields[2]
        }

        private fun liveHold(results: Bundle, before: String): String {
            tap(R.string.chat_live)
            val source = hold(R.string.dictation_press_live, repetitions = 5)
            visible(R.string.dictation_holding_live)
            val packets = mutableListOf<String>()
            val started = source.firstFrameMs
            var crossed = false
            await("live updates during a sustained press", 40_000) {
                receive(180)?.let { packets += it }
                ui {
                    val run = source.recording
                    check(tools.dictation === run && run.stage == Stage.RECORDING && run.isHeld && !run.incomplete)
                    check(chat.input.plain == before && chat.history.isEmpty() && tools.osc.target == target)
                    if (source.frames.get() * Segmenter.FRAME_MS > 14_000 && run.level > 0f) crossed = true
                    source.finished && marker.findAll(run.partial).count() >= source.repetitions
                }
            }
            check(crossed && source.samples.get() > 14 * 16_000)
            val full = ui { source.recording.partial }
            check(full.length > CHAT_LIMIT) { "Expected a transcript longer than one chatbox page" }
            // The last page may still be waiting for the 1.5 s live-send interval. Consume it before UP.
            val tail = recentSpeech(full)
            await("latest complete live page", 5_000) {
                if (packets.lastOrNull() != tail) receive(200)?.let { packets += it }
                packets.lastOrNull() == tail
            }
            check(packets.distinct().size >= 2 && packets.any { marker.findAll(it).count() >= 2 }) {
                "Live speech did not progress beyond a single sentence"
            }
            val held = SystemClock.elapsedRealtime() - started
            check(held > 14_000)
            event(MotionEvent.ACTION_UP)
            ended(source, Cue.RELEASED)
            val draft = ui { chat.input.plain }
            check(draft.startsWith(before) && draft.endsWith(full) && ui { chat.history.isEmpty() })
            check(receive(1_700) == null) { "Live-only release leaked a second post" }
            results.putLong("dictationHeldMs", held)
            results.putInt("dictationPcmMs", source.samples.get() / 16)
            results.putInt("dictationLivePackets", packets.size)
            results.putInt("dictationUnits", full.length)
            tap(R.string.chat_live)
            visible(R.string.chat_hold)
            return draft
        }

        /** A real focus transfer to another window of this activity, while auto-send is armed. */
        private fun loseFocus(before: String) {
            val source = hold(R.string.dictation_press_auto)
            transcript(source)
            val overlay = ui {
                Dialog(activity).apply {
                    setContentView(View(activity).apply { minimumWidth = 160; minimumHeight = 160 })
                    show()
                }
            }
            try {
                await("focus change") { ui { !activity.hasWindowFocus() && overlay.isShowing } }
                ended(source, Cue.CANCELLED)
                check(ui { chat.input.plain == before && chat.history.size == 1 })
            } finally {
                ui { overlay.dismiss() }
            }
            await("chat focus restored") { ui { activity.hasWindowFocus() } }
            // Finish our local event stream even if Android already delivered a cancel on focus loss.
            event(MotionEvent.ACTION_CANCEL)
            check(receive(1_700) == null) { "Auto-send escaped after the chat window lost focus" }
        }

        private fun accessibleDictation(before: String) {
            // Announcing the automatic posting mode is not consent to record or send.
            val previous = attempts.get()
            accessibilityAction(R.string.dictation_start_auto)
            accessibilityAction(R.string.dictation_abort)
            check(attempts.get() == previous && ui { tools.dictation == null })
            tap(R.string.chat_auto)
            visible(R.string.chat_hold)
            for (cancel in listOf(true, false)) {
                val source = Feed(pcm, 1)
                active = source
                check(next.compareAndSet(null, source))
                accessibilityAction(R.string.dictation_start)
                check(ui { tools.dictation == null } && source.opens.get() == 0)
                accessibilityAction(R.string.dictation_start, click = true)
                check(source.entered.await(6, TimeUnit.SECONDS))
                source.ready.countDown()
                await("assistive recording") { source.voicedFrame != null && ui {
                    source.recording.stage == Stage.RECORDING && source.recording.level > 0f
                } }
                if (cancel) {
                    accessibilityAction(R.string.dictation_abort)
                    ended(source, Cue.CANCELLED)
                    check(ui { chat.input.plain == before })
                } else {
                    transcript(source)
                    accessibilityAction(R.string.dictation_end, click = true)
                    ended(source, Cue.RELEASED)
                    check(ui { chat.input.plain.startsWith(before) && chat.input.plain.length > before.length })
                }
                check(ui { chat.history.size == 1 } && receive(250) == null)
            }
        }

        fun checkGestures(results: Bundle) {
            await("resumed isolated activity") { ui { tools.screen === activity && activity.hasWindowFocus() } }
            ui {
                check(tools.osc.target == target && !tools.osc.automatic)
                check(!tools.routes.online && tools.lanGranted && !chat.translate)
                tools.discovery.stop()
                tools.ui.page = Page.TEXT
                chat.editManual(DRAFT, false)
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                activity.setContent {
                    ToolboxTheme(activity) {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                            val content: @androidx.compose.runtime.Composable () -> Unit = {
                                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                                    ChatPage(tools, wide = false, openTarget = { error("Unexpected target prompt") },
                                        network = NetworkAccess { _, action -> action() },
                                        startDictation = this@Script::start)
                                }
                            }
                            if (Build.VERSION.SDK_INT >= 31) io.pocketosc.ui.GlassKit.Host(content) {} else content()
                        }
                    }
                }
            }
            await("installed offline recognizer and foreground chat", 90_000) { ui {
                activity.hasWindowFocus() && root.height > root.width && !tools.components.checking &&
                    tools.offline.dictationReady && tools.dictation == null
            } }
            results.putString("dictationBackend", ui { tools.speechBackend.name })
            tap(R.string.chat_voice)
            tap(R.string.chat_hold)
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 100L)
            check(attempts.get() == 0 && ui { tools.dictation == null && chat.input.plain == DRAFT })

            val normal = hold()
            visible(R.string.chat_listening)
            event(MotionEvent.ACTION_MOVE, 56)
            visible(R.string.chat_abandon)
            event(MotionEvent.ACTION_MOVE, 32)
            visible(R.string.chat_abandon)
            event(MotionEvent.ACTION_MOVE)
            visible(R.string.chat_listening)
            transcript(normal)
            val recognized = ui { normal.recording.partial }
            event(MotionEvent.ACTION_UP)
            ended(normal, Cue.RELEASED)
            val before = ui { chat.input.plain }
            check(before.startsWith(DRAFT) && before.endsWith(recognized) && marker.containsMatchIn(before))
            check(ui { chat.history.isEmpty() } && receive(250) == null)

            val abandoned = hold()
            transcript(abandoned)
            event(MotionEvent.ACTION_MOVE, 56)
            visible(R.string.chat_abandon)
            event(MotionEvent.ACTION_UP, 56)
            ended(abandoned, Cue.CANCELLED)
            visible(R.string.chat_cancel_voice)
            check(ui { chat.input.plain == before && chat.history.isEmpty() } && receive(250) == null)

            val draft = liveHold(results, before)
            tap(R.string.chat_auto)
            val automatic = hold(R.string.dictation_press_auto)
            visible(R.string.dictation_holding_auto)
            transcript(automatic)
            val spoken = ui { automatic.recording.partial }
            check(receive(150) == null) { "Auto-send posted before release" }
            event(MotionEvent.ACTION_UP)
            ended(automatic, Cue.RELEASED)
            check(receive(4_000) == spoken)
            check(ui { chat.input.plain == draft && chat.history.single().text == spoken })
            check(receive(300) == null)
            loseFocus(draft)
            check(attempts.get() == 5)
            results.putInt("dictationGestures", attempts.get())
            results.putString("dictationCues", "PASS")
            accessibleDictation(draft)
            results.putString("dictationAccessibility", "PASS")
        }

        fun finish() {
            active?.ready?.countDown()
            ui {
                tools.cancelDictation()
                chat.stop()
                activity.finish()
            }
            test.waitForIdleSync()
        }
    }
}
