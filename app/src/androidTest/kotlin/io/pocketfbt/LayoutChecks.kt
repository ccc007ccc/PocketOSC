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
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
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
import java.net.InetAddress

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
                    "$step (page=${activity.ui.page}, focused=${root.hasWindowFocus()}, locked=${activity.chat.locked})"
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
            await("Missing control: $label") { button(label, exact)?.isEnabled == true }
            check(button(label, exact)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Cannot click $label" }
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
        fun capture(name: String, dialog: Boolean = false): Bitmap {
            lateinit var bitmap: Bitmap
            test.runOnMainSync {
                val view = if (dialog) modal() else root
                check(!activity.ui.cameraOpen && view.isShown && view.hasWindowFocus()) { "$name must be visible" }
                bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
            }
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
            click("智能拆分", exact = true)
            await("Smart split did not enable") { activity.chat.split }
            click("智能拆分", exact = true)
            await("Smart split did not disable") { !activity.chat.split }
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
            capture("manual-translation", true).recycle()
            click("返回", exact = true)
            await("Model settings did not close") { root.hasWindowFocus() }
            val revision = activity.chat.revision
            click("语音翻译", exact = true)
            await("Default English preview") { find("35 / 144") != null }
            click("日语", exact = true)
            await("Multilingual preview") { find("44 / 144") != null }
            click("显示原文")
            await("Original and translations") { find("52 / 144") != null }
            click("长句", exact = true)
            click("下一页")
            await("Numbered continuation") { find("2/") != null }
            capture("translation-long").recycle()
            click("检查开麦", exact = true)
            await("Mic diagnostics not visible") { find("语音翻译 · 检查开麦") != null }
            click("检查开麦", exact = true)
            val probe = activity.tools.micProbe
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
            capture("mic-probe").recycle()
            click("返回语音翻译")
            await("Probe remained active after exit") { !activity.tools.targetLocked && probe.lastSignal == null }
            click("手动输入", exact = true)
            check(activity.chat.input.plain == "第二条草稿" && activity.chat.revision == revision)
            check(history == activity.chat.history)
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
                SystemClock.sleep(590)
                capture("input-to-template").recycle()
                await("Template switch failed") { activity.chat.input.telemetry && find("默认模板") != null }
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
                SystemClock.sleep(500)
                click(Page.TEXT.title)
                SystemClock.sleep(108)
                val transition = capture("$theme-transition")
                SystemClock.sleep(420)
                check(find("手动输入") != null && !activity.chat.input.telemetry)
                val text = capture("$theme-manual")
                check(!quest.sameAs(text)) { "Tab did not change" }
                if (ValueAnimator.areAnimatorsEnabled()) {
                    check(!transition.sameAs(quest) && !transition.sameAs(text)) { "No intermediate frame" }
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
