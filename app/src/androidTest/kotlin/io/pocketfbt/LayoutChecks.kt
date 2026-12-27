package io.pocketfbt

import android.animation.ValueAnimator
import android.app.Instrumentation
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import io.pocketfbt.translation.MUTE_ADDRESS
import io.pocketfbt.translation.MicSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Draw only our app with synthetic preferences. Do not capture the display, keyboard or camera. */
internal object LayoutChecks {
    @JvmStatic fun run(test: Instrumentation, settings: String, translationOnly: Boolean) {
        check(Build.VERSION.SDK_INT >= 29)
        val context = test.targetContext
        check(!context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) { "Unlock before testing animations" }
        val prefs = context.getSharedPreferences(settings, Context.MODE_PRIVATE)
        prefs.edit(commit = true) {
            clear()
            putString("address", "192.168.100.125")
            putString("quest", "192.168.100.125")
            putString("height", "175")
        }
        fun oscPort(json: String): Int? {
            val response = "HTTP/1.1 200 OK\r\nContent-Length: " + json.toByteArray().size + "\r\n\r\n" + json
            return readOscQuery(response.byteInputStream().buffered())
        }
        check(oscPort("""{"OSC_TRANSPORT":"UDP","OSC_PORT":9081}""") == 9081)
        check(oscPort("""{"OSC_TRANSPORT":"TCP","OSC_PORT":9090}""") == null)
        check(oscPort("""{"OSC_PORT":65536}""") == null)
        check(oscPort("{}") == 9000)
        val output = File(context.cacheDir, "layout").apply { mkdirs() }
        output.listFiles()?.filter { it.extension == "png" }?.forEach { it.delete() }
        val activity = test.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val dark = mutableStateOf(false)
        val narrow = mutableStateOf(false)
        val root = activity.window.decorView
        val automation = test.uiAutomation
        fun activeWindow(): AccessibilityNodeInfo? {
            // Compose can reuse virtual nodes while swapping editors or updating a counter.
            if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
            return automation.rootInActiveWindow
        }
        fun await(step: String, ready: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 4000
            while (!ready()) {
                check(SystemClock.uptimeMillis() < deadline) {
                    val labels = mutableListOf<String>()
                    fun describe(node: AccessibilityNodeInfo?) {
                        if (node == null || node.packageName != context.packageName || labels.size >= 24) return
                        if (node.isVisibleToUser) node.text?.toString()?.takeIf(String::isNotBlank)?.let(labels::add)
                        for (i in 0 until node.childCount) describe(node.getChild(i))
                    }
                    describe(activeWindow())
                    "$step (page=${activity.ui.page}, focused=${root.hasWindowFocus()}, " +
                        "locked=${activity.chat.locked}, telemetry=${activity.chat.input.telemetry}, visible=$labels)"
                }
                SystemClock.sleep(40)
            }
        }
        fun find(label: String, node: AccessibilityNodeInfo? = activeWindow(), exact: Boolean = false): AccessibilityNodeInfo? {
            if (node == null || node.packageName != context.packageName) return null
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label ||
                    !exact && node.text?.startsWith(label) == true)) return node
            for (i in 0 until node.childCount) find(label, node.getChild(i), exact)?.let { return it }
            return null
        }
        fun button(label: String, exact: Boolean = false): AccessibilityNodeInfo? {
            var node = find(label, exact = exact)
            while (node != null && !node.isClickable) node = node.parent
            return node
        }
        fun click(label: String, exact: Boolean = false) {
            // The accessibility tree can change while a dialog or page is settling.
            await("Cannot click: $label") {
                button(label, exact)?.let { it.isEnabled && it.performAction(AccessibilityNodeInfo.ACTION_CLICK) } == true
            }
        }
        fun checkSwitchRow(vararg labels: String) {
            val boxes = labels.map { label ->
                val rect = android.graphics.Rect()
                await("Missing switch semantics for $label") {
                    val node = button(label, exact = true)
                    if (node?.isCheckable == true) {
                        node.getBoundsInScreen(rect)
                        true
                    } else false
                }
                rect
            }
            check(boxes.zipWithNext().all { (left, right) ->
                left.right <= right.left && kotlin.math.abs(left.top - right.top) <= 2
            }) { "Compact switches do not fit in one row: $boxes" }
        }
        fun checkCompactSwitch(label: String, checked: Boolean, enabled: Boolean = true) {
            fun switchNode(): AccessibilityNodeInfo? {
                var node = find(label, exact = true)
                while (node != null && !node.isCheckable) node = node.parent
                return node
            }
            await("Expected switch $label checked=$checked enabled=$enabled") {
                switchNode()?.let { it.isChecked == checked && it.isEnabled == enabled } == true
            }
        }
        fun editor(node: AccessibilityNodeInfo? = activeWindow()): AccessibilityNodeInfo? {
            if (node == null || node.packageName != context.packageName) return null
            if (node.isVisibleToUser && node.isEditable) return node
            for (i in 0 until node.childCount) editor(node.getChild(i))?.let { return it }
            return null
        }
        fun type(text: String) {
            val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            check(editor()?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments) == true)
            await("Manual text not updated") { activity.chat.input.plain == text }
        }
        fun modal() = WindowInspector.getGlobalWindowViews().last { it !== root && it.isShown && it.hasWindowFocus() }
        fun windowFrame(): Bitmap {
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val frame = CountDownLatch(1)
            var result = PixelCopy.ERROR_UNKNOWN
            PixelCopy.request(activity.window, bitmap, { code ->
                result = code
                frame.countDown()
            }, Handler(Looper.getMainLooper()))
            check(frame.await(2, TimeUnit.SECONDS) && result == PixelCopy.SUCCESS) { "PixelCopy returned $result" }
            return bitmap
        }
        fun capture(name: String, dialog: Boolean = false): Bitmap {
            val view = if (dialog) modal() else root
            check(!activity.ui.cameraOpen && view.isShown && view.hasWindowFocus()) { "$name must be visible" }
            val bitmap = if (dialog) Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                test.runOnMainSync { view.draw(Canvas(it)) }
            } else windowFrame()
            val colors = mutableSetOf<Int>()
            for (x in 0 until bitmap.width step 13) for (y in 0 until bitmap.height step 13) {
                val color = bitmap.getPixel(x, y)
                if (color ushr 24 > 200) colors.add(color)
            }
            check(colors.size > 12) { "$name is blank or transparent" }
            File(output, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            return bitmap
        }
        fun bounds(label: String): android.graphics.Rect {
            val rect = android.graphics.Rect()
            var control: AccessibilityNodeInfo? = null
            await("No visible node for $label") {
                control = find(label, exact = true)
                control != null
            }
            checkNotNull(control).getBoundsInScreen(rect)
            return rect
        }
        fun scrollContent(up: Boolean) {
            val down = SystemClock.uptimeMillis()
            for (i in 0..20) {
                test.runOnMainSync {
                    val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 20 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                    val progress = i.coerceAtMost(19) / 19f
                    val y = root.height * if (up) .88f - .5f * progress else .38f + .5f * progress
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, root.width * .5f, y, 0)
                    root.dispatchTouchEvent(event)
                    event.recycle()
                }
                SystemClock.sleep(16)
            }
            SystemClock.sleep(280)
        }
        fun checkHeaderBlur() {
            if (Build.VERSION.SDK_INT < 31) return
            click("连接说明和后台设置")
            await("Quest help did not expand") { find("请在可信 Wi-Fi") != null }
            SystemClock.sleep(250)
            val tab = bounds(Page.QUEST.title)
            val title = bounds("Pocket")
            val origin = IntArray(2)
            test.runOnMainSync { root.getLocationOnScreen(origin) }
            val density = root.resources.displayMetrics.density
            fun scroll(up: Boolean) {
                val down = SystemClock.uptimeMillis()
                for (i in 0..24) {
                    test.runOnMainSync {
                        val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 24 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                        val dy = i.coerceAtMost(22) * 7
                        val y = tab.bottom - origin[1] + (if (up) 190 - dy else 36 + dy) * density
                        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, root.width * .5f, y, 0)
                        root.dispatchTouchEvent(event)
                        event.recycle()
                    }
                    SystemClock.sleep(20)
                }
            }
            scroll(up = false)
            val before = capture("light-quest-header-at-rest")
            scroll(up = true)
            val after = capture("light-quest-blurred-header")
            check(bounds(Page.QUEST.title) == tab && bounds("Pocket") == title) { "The header moved with the content" }
            // Sample across the card's left edge in the clear strip below the tabs.
            // A solid overlay has no change; a translucent one leaves a sharp edge.
            val y = tab.centerY() - origin[1] + (32 * density).toInt()
            val edge = (0..49).map { dp ->
                val x = (dp * density).toInt()
                ((before.getPixel(x, y) shr 16) and 255) - ((after.getPixel(x, y) shr 16) and 255)
            }
            before.recycle()
            after.recycle()
            val range = edge.max() - edge.min()
            val step = edge.zipWithNext().maxOf { (left, right) -> kotlin.math.abs(left - right) }
            check(range >= 10 && step <= range / 3) { "Expected a visible, blurred card edge under the header: $edge" }
            scroll(up = false)
            click("收起说明")
        }
        fun dragTab(from: Page, to: Page) {
            val start = bounds(from.title)
            val end = bounds(to.title)
            val origin = IntArray(2)
            test.runOnMainSync { root.getLocationOnScreen(origin) }
            val down = SystemClock.uptimeMillis()
            for (i in 0..16) {
                val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 16 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                val x = start.centerX() + (end.centerX() - start.centerX()) * (i / 16f)
                test.runOnMainSync {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        x - origin[0], (start.centerY() - origin[1]).toFloat(), 0)
                    root.dispatchTouchEvent(event)
                    event.recycle()
                }
                SystemClock.sleep(17)
            }
            await("Tab drag failed $from -> $to") { activity.ui.page == to }
            SystemClock.sleep(380)
        }
        fun checkHelp() {
            click("网页", exact = true)
            await("Web dialog") { button("锁屏掉线") != null }
            SystemClock.sleep(520)
            val before = bounds("开启网页")
            click("锁屏掉线")
            repeat(12) {
                val current = bounds("开启网页")
                check(kotlin.math.abs(current.right - before.right) <= 2) { "Help width changed $before -> $current" }
                SystemClock.sleep(24)
            }
            await("Missing expanded settings") { button("通知设置") != null }
            click("收起说明")
            SystemClock.sleep(280)
            await("Collapsed web action missing") { button("开启网页", exact = true) != null }
            check(bounds("开启网页").right == before.right)
            click("取消", exact = true)
            await("Dialog did not release focus") { root.hasWindowFocus() && find("手动输入") != null }
        }
        fun swipeBack() {
            val first = bounds(Page.TEXT.title)
            val second = bounds(Page.QUEST.title)
            val origin = IntArray(2)
            test.runOnMainSync { root.getLocationOnScreen(origin) }
            val y = first.centerY() - origin[1] - (14 * root.resources.displayMetrics.density).toInt()
            // Sample a point the indicator must cross, away from its text and the live dot.
            fun sample(position: Float): Int {
                val left = first.centerX() - origin[0]
                val coord = left + ((second.centerX() - first.centerX()) * position).toInt()
                var color = 0
                test.runOnMainSync {
                    val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                    root.draw(Canvas(bitmap).apply { translate(-coord.toFloat(), -y.toFloat()) })
                    color = bitmap.getPixel(0, 0)
                    bitmap.recycle()
                }
                return color
            }
            val resting = sample(.31f)
            fun swipe(reverse: Boolean) {
                val start = SystemClock.uptimeMillis()
                for (i in 0..16) {
                    val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 16 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                    val fraction = if (reverse && i > 8) 16 - i else i
                    test.runOnMainSync {
                        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                            root.width * (.08f + fraction * .052f), root.height * .41f, 0)
                        root.dispatchTouchEvent(event)
                        event.recycle()
                    }
                    SystemClock.sleep(17)
                    if (i == 8) {
                        SystemClock.sleep(110)
                        check(activity.ui.page == Page.QUEST && sample(.31f) != resting) {
                            "Selection must move before pointer up"
                        }
                    }
                }
            }
            swipe(reverse = true)
            await("Selection failed to return") { activity.ui.page == Page.QUEST && sample(.31f) == resting }
            SystemClock.sleep(370)
            swipe(reverse = false)
            await("Swipe did not settle on text") { activity.ui.page == Page.TEXT && find("默认模板") != null }
        }
        fun checkTranslation(socket: DatagramSocket, original: OscTarget) {
            val history = activity.chat.history
            checkSwitchRow("实时显示", "翻译", "智能拆分")
            check(button("智能拆分", exact = true)?.isChecked == false)
            click("智能拆分", exact = true)
            await("Smart split did not enable") { activity.chat.split && button("智能拆分", exact = true)?.isChecked == true }
            capture("manual-switches-on").recycle()
            click("智能拆分", exact = true)
            await("Smart split did not disable") { !activity.chat.split && button("智能拆分", exact = true)?.isChecked == false }
            click("实时显示", exact = true)
            await("Missing live consent") { find("开启实时显示？") != null }
            check(!activity.chat.live)
            click("取消", exact = true)
            await("Cancelled live consent") { root.hasWindowFocus() && !activity.chat.live }
            click("实时显示", exact = true)
            click("开启实时显示", exact = true)
            await("Live mode did not start") { activity.chat.live }
            socket.soTimeout = 5000
            val update = DatagramPacket(ByteArray(1024), 1024)
            socket.receive(update)
            check(String(update.data, 0, update.length, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() } ==
                listOf("/chatbox/input", ",sTF", "第二条草稿"))
            click("实时显示", exact = true)
            await("Live mode did not end") { !activity.tools.targetLocked }
            click("发送选项")
            click("翻译设置")
            await("Missing offline translation settings") { find("离线翻译", exact = true) != null }
            await("Model settings window did not get focus") {
                WindowInspector.getGlobalWindowViews().any { it !== root && it.isShown && it.hasWindowFocus() }
            }
            checkCompactSwitch("随译文显示原文", activity.chat.showOriginal)
            click("随译文显示原文", exact = true)
            checkCompactSwitch("随译文显示原文", !activity.chat.showOriginal)
            click("随译文显示原文", exact = true)
            checkCompactSwitch("随译文显示原文", activity.chat.showOriginal)
            capture("manual-translation", true).recycle()
            click("返回", exact = true)
            await("Model settings did not close") { root.hasWindowFocus() }
            val revision = activity.chat.revision
            val loopback = activity.osc.target
            test.runOnMainSync { check(activity.setOscTarget(OscTarget())) }
            click("语音翻译", exact = true)
            await("Missing VRChat voice setup") {
                find("VRChat 语音翻译", exact = true) != null && button("选择目标设备", exact = true)?.isEnabled == true
            }
            check(find("本机试译") == null && find("长按说话") == null && find("查看固定样例") == null)
            check(find("检查开麦") == null && button("开启头顶字幕", exact = true) == null)
            check(activity.osc.target.endpoint == null && activity.tools.voice == null)
            await("Offline models should be an ordinary action") {
                button("离线模型", exact = true)?.let { it.isEnabled && !it.isCheckable } == true
            }
            SystemClock.sleep(300)
            capture("voice-no-target").recycle()
            click("离线模型", exact = true)
            await("Offline voice model dialog did not open") { find("语音翻译 · 离线模型", exact = true) != null }
            click("返回", exact = true)
            await("Offline voice model dialog did not close") { root.hasWindowFocus() }
            scrollContent(up = true)
            checkSwitchRow("英语", "日语", "韩语")
            checkSwitchRow("显示原文", "语种标签")
            checkCompactSwitch("英语", checked = true, enabled = false)
            checkCompactSwitch("语种标签", checked = false)
            click("语种标签", exact = true)
            checkCompactSwitch("语种标签", checked = true)
            click("语种标签", exact = true)
            checkCompactSwitch("语种标签", checked = false)
            click("日语", exact = true)
            checkCompactSwitch("日语", checked = true)
            click("显示原文")
            checkCompactSwitch("显示原文", checked = true)
            check(activity.tools.voice == null && !activity.tools.targetLocked)
            // Exercise the read-only receiver directly. The user-facing flow has no diagnostic page.
            val probe = activity.tools.micProbe
            test.runOnMainSync {
                check(activity.setOscTarget(loopback))
                probe.start(socket.localAddress as Inet4Address)
            }
            try {
                await("Mic probe failed to start") { probe.running }
                val ports = checkNotNull(probe.ports)
                check(ports.address == LOCAL_OSC_HOST)
                test.runOnMainSync {
                    check(!activity.setOscTarget(original) && !activity.tools.useAutomaticTarget())
                    check(activity.tools.webRequest(org.json.JSONObject().put("action", "state")).getBoolean("targetLocked"))
                }
                for ((index, tag) in listOf("T", "F", "T").withIndex()) {
                    val bytes = (MUTE_ADDRESS + "\u0000".repeat(4 - MUTE_ADDRESS.length % 4) + ",$tag\u0000\u0000").toByteArray()
                    socket.send(DatagramPacket(bytes, bytes.size, socket.localAddress, ports.udp))
                    await("Missed mic status $index") { probe.readings.size == index + 1 }
                }
                check(probe.readings.map { it.event } == listOf(MicSignal.MUTED, MicSignal.OPEN, MicSignal.MUTED))
            } finally {
                test.runOnMainSync { probe.stop() }
            }
            await("Probe remained active after exit") { !activity.tools.targetLocked && probe.lastSignal == null }
            click("手动输入", exact = true)
            await("Manual editor did not return") { editor()?.text?.contains("第二条草稿") == true }
            check(activity.chat.input.plain == "第二条草稿" && activity.chat.revision == revision)
            check(history == activity.chat.history)
            click("切换到语音输入", exact = true)
            await("Voice input did not replace the editor") {
                button("切换到键盘", exact = true) != null && editor() == null &&
                    (find("按住说话", exact = true) != null || find("离线语音模型", exact = true) != null)
            }
            check(activity.tools.dictation == null && activity.chat.input.plain == "第二条草稿")
            checkSwitchRow("实时显示", "自动发送", "翻译", "智能拆分")
            checkCompactSwitch("实时显示", false)
            checkCompactSwitch("自动发送", false)
            click("实时显示", exact = true)
            await("Missing voice live consent") { find("开启语音实时显示？", exact = true) != null }
            click("取消", exact = true)
            checkCompactSwitch("实时显示", false)
            click("实时显示", exact = true)
            click("开启实时显示", exact = true)
            checkCompactSwitch("实时显示", true)
            checkCompactSwitch("自动发送", false)
            check(!activity.chat.live)
            click("自动发送", exact = true)
            await("Missing voice auto-send consent") { find("开启语音自动发送？", exact = true) != null }
            click("开启自动发送", exact = true)
            checkCompactSwitch("自动发送", true)
            capture("manual-voice-switches-on").recycle()
            click("实时显示", exact = true)
            checkCompactSwitch("实时显示", false)
            checkCompactSwitch("自动发送", true)
            click("切换到键盘", exact = true)
            await("Voice input did not restore the keyboard editor") {
                button("切换到语音输入", exact = true) != null && editor()?.text?.contains("第二条草稿") == true
            }
            if (Build.VERSION.SDK_INT >= 30) {
                test.runOnMainSync { root.windowInsetsController?.hide(WindowInsets.Type.ime()) }
                await("Keyboard stayed open after input-mode check") {
                    root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
                }
            }
            check(find("自动发送", exact = true) == null)
            test.runOnMainSync { narrow.value = true }
            click("切换到语音输入", exact = true)
            checkSwitchRow("实时显示", "自动发送", "翻译", "智能拆分")
            checkCompactSwitch("实时显示", false)
            checkCompactSwitch("自动发送", false)
            capture("narrow-manual-voice").recycle()
            click("切换到键盘", exact = true)
            test.runOnMainSync { narrow.value = false; root.windowInsetsController?.hide(WindowInsets.Type.ime()) }
            check(activity.tools.dictation == null && activity.chat.revision == revision && activity.chat.history == history)
        }
        fun checkManual() {
            check(!activity.chat.input.telemetry && !activity.monitor.running)
            val original = activity.osc.target
            test.runOnMainSync { check(activity.setOscTarget(OscTarget())) }
            type("未设置目标也能先编辑")
            await("No destination action") { button("设置 OSC 目标")?.isEnabled == true }
            check(button("发送一次")?.isEnabled == true)
            test.runOnMainSync { check(!activity.chat.send(Delivery.POST)) }
            capture("manual-no-target").recycle()
            DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { socket ->
                test.runOnMainSync { check(activity.setOscTarget(OscTarget("", socket.localPort))) }
                click("设置 OSC 目标")
                click("仅本机", exact = true)
                await("Loopback address was not filled") { find("127.0.0.1", exact = true) != null }
                click("保存", exact = true)
                await("Loopback target did not save") { activity.osc.target == OscTarget("127.0.0.1", socket.localPort) }
                check(!activity.osc.automatic && activity.chat.input.plain == "未设置目标也能先编辑")
                test.runOnMainSync {
                    val scope = CoroutineScope(Dispatchers.Main.immediate)
                    try {
                        // Fail or cancel before network I/O. Neither case may consume the draft.
                        for (cancel in listOf(false, true)) {
                            val chat = ChatSession(prefs, scope, activity.monitor, activity.osc, TextProcessor {
                                if (cancel) awaitCancellation() else error("Simulated processing failure")
                            }) {}
                            chat.edit(chat.input.edit("保留草稿"))
                            val revision = chat.revision
                            check(chat.send(Delivery.POST))
                            if (cancel) {
                                check(chat.locked && !chat.send(Delivery.POST))
                                chat.stop()
                            } else check(chat.output.contains("失败"))
                            check(!chat.locked && chat.input.plain == "保留草稿" && chat.revision == revision)
                        }
                    } finally {
                        scope.cancel()
                    }
                }
                socket.soTimeout = 2500
                val message = "你好，世界 🌍\n{cpu} 原样发送"
                fun receive(tag: String, expected: String = message) {
                    val packet = DatagramPacket(ByteArray(1024), 1024)
                    socket.receive(packet)
                    val data = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    check(data.split('\u0000').filter { it.isNotEmpty() } == listOf("/chatbox/input", tag, expected))
                    await("Chat still locked") { !activity.chat.locked }
                }
                check(editor()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                if (Build.VERSION.SDK_INT >= 30) await("Manual IME not visible") {
                    root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                }
                SystemClock.sleep(370)
                type("字".repeat(145))
                await("Overflow not indicated") { find("145 / 144") != null && button("发送一次")?.isEnabled == false }
                capture("input-overflow").recycle()
                check(activity.chat.problem.isNotEmpty())
                type("行\n".repeat(9))
                SystemClock.sleep(230)
                capture("input-lines").recycle()
                await("Line overflow not indicated") { find("10 / 9 行") != null && button("发送一次")?.isEnabled == false }
                type(message)
                await("Send hidden by IME") { button("发送一次")?.isEnabled == true }
                SystemClock.sleep(280)
                capture("input-keyboard").recycle()
                click("发送选项")
                click("填入草稿")
                receive(",sFF")
                check(activity.chat.input.plain == message && activity.chat.history.isEmpty())
                // UDP can arrive before the popup exit and the next Compose frame.
                await("Draft popup did not close") { root.hasWindowFocus() && find("填入草稿") == null }
                await("Editor lost focus after game draft") { editor()?.isFocused == true }
                await("Send button disabled after draft") { button("发送一次")?.isEnabled == true }
                val beforePost = activity.chat.revision
                test.runOnMainSync {
                    val now = SystemClock.uptimeMillis()
                    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                        root.dispatchKeyEvent(KeyEvent(now, now, action, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_CTRL_ON))
                    }
                }
                receive(",sTF")
                await("Keyboard send did not consume draft") { activity.chat.input.plain.isEmpty() }
                check(activity.chat.revision == beforePost + 1)
                check(find("公开发送一次？") == null)
                type(message)
                click("发送一次")
                receive(",sTF")
                await("Button send did not consume draft") { activity.chat.input.plain.isEmpty() && find("已发送一次") != null }
                check(find("公开发送一次？") == null)
                test.runOnMainSync { check(!activity.chat.send(Delivery.POST)) }
                type("第二条草稿")
                check(!prefs.all.containsValue("第二条草稿"))
                check(activity.chat.history.map { it.text } == listOf(message, message))
                check(activity.chat.history.map { it.id }.distinct().size == 2)
                await("No copy button") { button("复制") != null }
                click("复制")
                click(Page.SETTINGS.title, exact = true)
                SystemClock.sleep(520)
                capture("settings").recycle()
                val sound = activity.chat.input.sound
                checkCompactSwitch("发送提示音", sound)
                click("发送提示音", exact = true)
                checkCompactSwitch("发送提示音", !sound)
                click("发送提示音", exact = true)
                checkCompactSwitch("发送提示音", sound)
                val seconds = activity.chat.input.seconds
                val other = if (seconds == 3) 5 else 3
                click("每 $seconds 秒")
                click("每 $other 秒", exact = true)
                await("Broadcast interval did not change") { activity.chat.input.seconds == other }
                click("每 $other 秒")
                click("每 $seconds 秒", exact = true)
                await("Broadcast interval did not reset") { activity.chat.input.seconds == seconds }
                click("选择目标设备", exact = true)
                click("取消", exact = true)
                await("Target settings did not close") { root.hasWindowFocus() }
                click("网页控制", exact = true)
                await("Web control settings did not open") { button("开启网页", exact = true) != null }
                click("取消", exact = true)
                await("Web control settings did not close") { root.hasWindowFocus() }
                click("添加常用语")
                val phrase = "马上回来 🌍"
                await("Phrase editor") { editor() != null }
                val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, phrase) }
                check(editor()?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true)
                click("保存常用语")
                await("Phrase not saved") { activity.tools.phrases.items == listOf(phrase) }
                check(PhraseStore(prefs).items == listOf(phrase))
                click(Page.TEXT.title)
                SystemClock.sleep(540)
                val revision = activity.chat.revision
                click(phrase)
                receive(",sTF", phrase)
                check(activity.chat.history.map { it.text } == listOf(message, message, phrase))
                check(activity.chat.input.plain == "第二条草稿" && activity.chat.revision == revision)
                SystemClock.sleep(420)
                capture("manual-history").recycle()
                checkTranslation(socket, original)
                click("监控模板")
                SystemClock.sleep(90)
                val intermediate = windowFrame()
                SystemClock.sleep(310)
                val settled = capture("input-to-template")
                if (ValueAnimator.areAnimatorsEnabled()) {
                    val y = root.height / 3
                    val changed = (0 until root.width step 4).count { x ->
                        intermediate.getPixel(x, y) != settled.getPixel(x, y)
                    }
                    check(changed >= root.width / 32) { "Monitoring template did not have an intermediate frame" }
                }
                intermediate.recycle()
                settled.recycle()
                await("Template switch failed") { activity.chat.input.telemetry && find("默认模板") != null }
                click("精简模板", exact = true)
                await("Short template did not apply") { activity.chat.input.template == SHORT_TEMPLATE }
                for ((label, token) in listOf("机型" to "{model}", "芯片" to "{soc}", "显卡" to "{gpuName}")) {
                    click(label, exact = true)
                    await("Template did not insert $token") { token in activity.chat.input.template }
                }
                click("默认模板", exact = true)
                await("Default template did not apply") { activity.chat.input.template == DEFAULT_TEMPLATE }
                checkCompactSwitch("发送提示音", sound)
                click("发送提示音", exact = true)
                checkCompactSwitch("发送提示音", !sound)
                check(activity.chat.input.sound == !sound)
                click("发送提示音", exact = true)
                checkCompactSwitch("发送提示音", sound)
                check(activity.chat.input.plain == "第二条草稿")
                click("手动输入")
                await("Manual switch failed") { !activity.chat.input.telemetry && find("发送选项") != null }
                check(activity.chat.input.plain == "第二条草稿" && editor()?.text?.contains("第二条草稿") == true) {
                    "Lost unsent text: " + activity.chat.input.plain.length + " units, field=" + editor()?.text?.length
                }
                click("发送选项")
                click("清空草稿")
                await("Clear failed") { activity.chat.input.plain.isEmpty() && find("0 / 144") != null }
                test.runOnMainSync { check(activity.setOscTarget(original)) }
            }
        }
        try {
            test.runOnMainSync {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                activity.setContent {
                    val config = Configuration(LocalConfiguration.current)
                    val nightMode = if (dark.value) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                    config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
                    CompositionLocalProvider(LocalConfiguration provides config) {
                        Box(if (narrow.value) Modifier.widthIn(max = 320.dp) else Modifier) { ToolboxContent(activity) }
                    }
                }
            }
            await("Default text page missing") {
                activity.ui.page == Page.TEXT && find("手动输入") != null && button(Page.QUEST.title) != null
            }
            check(Page.entries.map { it.title } == listOf("OSC 文本", "Quest 监控", "身体追踪", "设置"))
            if (translationOnly) {
                val original = activity.osc.target
                DatagramSocket(0, InetAddress.getByName(LOCAL_OSC_HOST)).use { socket ->
                    test.runOnMainSync {
                        check(activity.setOscTarget(OscTarget(LOCAL_OSC_HOST, socket.localPort)))
                        activity.chat.edit(activity.chat.input.edit("第二条草稿"))
                    }
                    checkTranslation(socket, original)
                }
                return
            }
            checkHelp()
            dragTab(Page.TEXT, Page.QUEST)
            for (theme in listOf("light", "dark")) {
                test.runOnMainSync { dark.value = theme == "dark"; activity.ui.page = Page.QUEST }
                SystemClock.sleep(850)
                await("Monitor page not visible") { find("无线 ADB") != null }
                val quest = capture("$theme-quest")
                click("OSC 目标")
                SystemClock.sleep(550)
                check(find("使用头显 IP") != null)
                capture("$theme-target", true).recycle()
                if (theme == "light" && Build.VERSION.SDK_INT >= 30) {
                    click("192.168.100.125")
                    await("IME was not shown") { modal().rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }
                    SystemClock.sleep(320)
                    capture("$theme-keyboard", true).recycle()
                }
                click("取消")
                await("Target dialog did not release focus") { root.hasWindowFocus() }
                click(Page.TEXT.title, exact = true)
                SystemClock.sleep(108)
                val transition = capture("$theme-transition")
                await("OSC text tab did not settle on manual mode") {
                    activity.ui.page == Page.TEXT && find("手动输入") != null && !activity.chat.input.telemetry
                }
                SystemClock.sleep(340)
                val text = capture("$theme-manual")
                check(!quest.sameAs(text)) { "Tab did not change" }
                if (ValueAnimator.areAnimatorsEnabled()) {
                    check(!transition.sameAs(quest) && !transition.sameAs(text)) { "No intermediate frame" }
                }
                if (theme == "light") {
                    click(Page.QUEST.title, exact = true)
                    await("Quest page missing for blur check") { activity.ui.page == Page.QUEST && find("无线 ADB") != null }
                    SystemClock.sleep(340)
                    checkHeaderBlur()
                    click(Page.TEXT.title, exact = true)
                    await("OSC text missing after blur check") { activity.ui.page == Page.TEXT && find("手动输入") != null }
                }
                quest.recycle(); transition.recycle(); text.recycle()
                if (theme == "light") checkManual()
                click("监控模板")
                await("Template missing") { find("默认模板") != null }
                SystemClock.sleep(380)
                capture("$theme-text").recycle()
                click(Page.TRACKING.title)
                SystemClock.sleep(530)
                check(activity.ui.page == Page.TRACKING && find("无线 ADB") == null)
                capture("$theme-tracking").recycle()
                if (activity.models.ready(activity.ui.model)) {
                    click(activity.ui.model.label)
                    await("Component dialog") { find("模型与运行库") != null }
                    SystemClock.sleep(310)
                    capture("$theme-components", true).recycle()
                    click("共享运行库")
                    SystemClock.sleep(400)
                    capture("$theme-runtimes", true).recycle()
                    click("完成")
                    SystemClock.sleep(320)
                }
                click(Page.QUEST.title)
                await("Quest tab missing") { find("无线 ADB") != null }
                SystemClock.sleep(380)
                swipeBack()
                click("手动输入")
                await("Manual mode missing") { !activity.chat.input.telemetry }
            }
            val switches = 15
            repeat(switches) { i ->
                test.runOnMainSync { activity.ui.page = Page.entries[i % Page.entries.size] }
                SystemClock.sleep(58)
            }
            SystemClock.sleep(560)
            check(activity.ui.page == Page.entries[(switches - 1) % Page.entries.size] && !activity.ui.cameraOpen)
            check(find("默认模板") == null && find("无线 ADB") == null)
            test.runOnMainSync { activity.ui.page = Page.QUEST; narrow.value = true }
            SystemClock.sleep(650)
            capture("narrow-quest").recycle()
            click(Page.TEXT.title)
            SystemClock.sleep(550)
            checkSwitchRow("实时显示", "翻译", "智能拆分")
            capture("narrow-manual").recycle()
            dragTab(Page.TEXT, Page.QUEST)
            check(find("无线 ADB") != null)
            capture("solid-quest").recycle()
            test.runOnMainSync {
                narrow.value = false
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            await("Activity did not rotate") { root.width > root.height }
            SystemClock.sleep(600)
            for (page in Page.entries) {
                if (activity.ui.page != page) click(page.title)
                SystemClock.sleep(590)
                check(activity.ui.page == page)
                capture("landscape-" + page.name.lowercase()).recycle()
            }
            if (Build.VERSION.SDK_INT >= 30) {
                click(Page.TEXT.title)
                SystemClock.sleep(460)
                type("横屏输入 · 你好")
                check(editor()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                await("Landscape IME not shown") { root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }
                SystemClock.sleep(450)
                capture("landscape-keyboard").recycle()
                await("Landscape send hidden by IME") { button("发送一次")?.isEnabled == true }
            }
        } finally {
            test.runOnMainSync { activity.finish() }
            test.waitForIdleSync()
            prefs.edit(commit = true) { clear() }
        }
    }
}
