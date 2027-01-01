package io.pocketosc

import android.animation.ValueAnimator
import android.app.Instrumentation
import io.pocketosc.translation.GgufDevice
import io.pocketosc.translation.TextModel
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
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import io.pocketosc.components.GGUF_RUNTIME
import io.pocketosc.components.QNN_ASR_RUNTIME
import io.pocketosc.translation.MT_COMPONENT
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.edit
import io.pocketosc.chat.ChatSession
import io.pocketosc.chat.DEFAULT_TEMPLATE
import io.pocketosc.chat.FULL_TEMPLATE
import io.pocketosc.chat.HEART_TEMPLATE
import io.pocketosc.chat.Delivery
import io.pocketosc.chat.PhraseStore
import io.pocketosc.chat.SHORT_TEMPLATE
import io.pocketosc.chat.TextProcessor
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.network.readOscNode
import io.pocketosc.network.vrchatOscPort
import io.pocketosc.pose.componentId
import io.pocketosc.ui.ToolboxContent
import io.pocketosc.web.webRequest
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel

/** Draw only our app with synthetic preferences. Do not capture the display, keyboard or camera. */
internal object LayoutChecks {
    @JvmStatic fun run(test: Instrumentation, settings: String, translationOnly: Boolean, gallery: Boolean, motion: Boolean,
                       glass: Boolean, landscapeOnly: Boolean, modelDevices: Boolean, engineSetup: String?, releaseCheck: Boolean,
                       benchmark: String?, extensionLayout: Boolean, extensionInstall: Boolean, trackingUi: Boolean) {
        check(Build.VERSION.SDK_INT >= 29 && test.targetContext.packageName == "io.pocketosc.check")
        val context = test.targetContext
        val prefs = context.getSharedPreferences(settings, Context.MODE_PRIVATE)
        prefs.edit(commit = true) {
            clear()
            putString("address", "192.168.100.125")
            putString("quest", "192.168.100.125")
            putString("height", "175")
        }
        fun oscPort(json: String): Int? {
            val response = "HTTP/1.1 200 OK\r\nContent-Length: " + json.toByteArray().size + "\r\n\r\n" + json
            return readOscNode(response.byteInputStream().buffered())?.let(::vrchatOscPort)
        }
        check(oscPort("""{"OSC_TRANSPORT":"UDP","OSC_PORT":9081}""") == 9081)
        check(oscPort("""{"OSC_TRANSPORT":"TCP","OSC_PORT":9090}""") == null)
        check(oscPort("""{"OSC_PORT":65536}""") == null)
        check(oscPort("{}") == 9000)
        val output = File(context.cacheDir, "layout").apply { mkdirs() }
        output.listFiles()?.filter { it.extension == "png" }?.forEach { it.delete() }
        val activity = test.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val picker = if (engineSetup == null && benchmark == null) null else TestDocumentPicker(context)
        val dark = mutableStateOf(false)
        val narrow = mutableStateOf(false)
        val root = activity.window.decorView
        val automation = test.uiAutomation
        fun activeWindow(): AccessibilityNodeInfo? {
            // Compose can reuse virtual nodes while swapping editors or updating a counter.
            if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
            return automation.fixtureRoot(activity)
        }
        fun await(step: String, timeoutMs: Long = 6000, ready: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            while (!ready()) {
                check(SystemClock.uptimeMillis() < deadline) {
                    val labels = mutableListOf<String>()
                    fun describe(node: AccessibilityNodeInfo?) {
                        if (node == null || node.packageName != context.packageName || labels.size >= 24) return
                        if (node.isVisibleToUser) (node.text ?: node.contentDescription)?.toString()?.takeIf(String::isNotBlank)?.let(labels::add)
                        for (i in 0 until node.childCount) describe(node.getChild(i))
                    }
                    describe(activeWindow())
                    "$step (page=${activity.ui.page}, focused=${root.hasWindowFocus()}, " +
                        "locked=${activity.chat.locked}, telemetry=${activity.chat.input.telemetry}, visible=$labels)"
                }
                SystemClock.sleep(40)
            }
        }
        fun find(label: String, node: AccessibilityNodeInfo? = activeWindow(), exact: Boolean = false,
                 descriptionOnly: Boolean = false): AccessibilityNodeInfo? {
            if (node == null || node.packageName != context.packageName) return null
            if (node.isVisibleToUser && (node.contentDescription?.toString() == label ||
                    !descriptionOnly && (node.text?.toString() == label || !exact && node.text?.startsWith(label) == true))) return node
            for (i in 0 until node.childCount) find(label, node.getChild(i), exact, descriptionOnly)?.let { return it }
            return null
        }
        fun button(label: String, exact: Boolean = false, tree: AccessibilityNodeInfo? = activeWindow(),
                   includeSelected: Boolean = false): AccessibilityNodeInfo? {
            fun visibleButton(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (node == null || node.packageName != context.packageName) return null
                if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label ||
                        !exact && node.text?.startsWith(label) == true)) {
                    var parent: AccessibilityNodeInfo? = node
                    while (parent != null && !parent.isClickable && !(includeSelected && parent.isSelected)) parent = parent.parent
                    if (parent != null) return parent
                }
                for (i in 0 until node.childCount) visibleButton(node.getChild(i))?.let { return it }
                return null
            }
            return visibleButton(tree)
        }
        fun click(label: String, exact: Boolean = false) {
            // The accessibility tree can change while a dialog or page is settling.
            await("Cannot click: $label") {
                button(label, exact)?.let { it.isEnabled && it.performAction(AccessibilityNodeInfo.ACTION_CLICK) } == true
            }
        }
        fun checkSwitchRow(vararg labels: String) {
            // Inspect a single accessibility tree after the IME/width transition.
            // Reading each rect from a different frame can mix keyboard positions.
            await("Switches must be fully visible in a single row: ${labels.toList()}") {
                val tree = activeWindow() ?: return@await false
                val boxes = labels.map { label ->
                    val node = button(label, exact = true, tree = tree)?.takeIf { it.isCheckable }
                        ?: return@await false
                    android.graphics.Rect().also(node::getBoundsInScreen)
                }
                val menu = android.graphics.Rect()
                button("发送选项", exact = true, tree = tree)?.getBoundsInScreen(menu) ?: return@await false
                boxes.last().right <= menu.left && boxes.last().width() >= boxes.first().width() - 2 &&
                    boxes.zipWithNext().all { (left, right) ->
                        left.right <= right.left && kotlin.math.abs(left.top - right.top) <= 2
                    }
            }
        }
        @Suppress("DEPRECATION")
        fun AccessibilityNodeInfo.isOn() = if (Build.VERSION.SDK_INT >= 36)
            getChecked() == AccessibilityNodeInfo.CHECKED_STATE_TRUE else isChecked
        fun checkCompactSwitch(label: String, checked: Boolean, enabled: Boolean = true) {
            fun switchNode(): AccessibilityNodeInfo? {
                var node = find(label, exact = true)
                while (node != null && !node.isCheckable) node = node.parent
                return node
            }
            await("Expected switch $label checked=$checked enabled=$enabled") {
                switchNode()?.let { it.isOn() == checked && it.isEnabled == enabled } == true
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
            await("Cannot edit") { editor()?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments) == true }
            await("Manual text not updated") { activity.chat.input.plain == text }
        }
        fun focusedModal() = WindowInspector.getGlobalWindowViews().lastOrNull {
            it !== root && it.isShown && it.hasWindowFocus()
        }
        fun modal() = checkNotNull(focusedModal()) { "No focused modal" }
        fun windowOf(view: View): Window? {
            if (view is DialogWindowProvider) return view.window
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                windowOf(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        fun assertSecure(protected: Boolean) {
            // Android can dispatch focus loss and focus gain on different frames. Read both
            // windows in one main-thread turn, then report failures on the test thread.
            val flag = WindowManager.LayoutParams.FLAG_SECURE
            var mainSecure = false
            var focusedSecure: Boolean? = null
            await("No focused window for screenshot policy") {
                test.runOnMainSync {
                    mainSecure = activity.window.attributes.flags and flag != 0
                    focusedSecure = if (root.hasWindowFocus()) mainSecure
                        else focusedModal()?.let(::windowOf)?.let { it.attributes.flags and flag != 0 }
                }
                focusedSecure != null
            }
            check(!mainSecure) { "Main window unexpectedly restricts screen capture" }
            check(focusedSecure == protected) { "Incorrect screenshot policy" }
        }
        fun windowFrame(window: Window? = activity.window, root: View = checkNotNull(window).decorView): Bitmap {
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val frame = CountDownLatch(1)
            var result = PixelCopy.ERROR_UNKNOWN
            if (Build.VERSION.SDK_INT >= 34) {
                // Compose Popup owns a ViewRoot but no Dialog Window. Read just this app's
                // hardware buffer, even when the underlying page is visible through glass.
                val request = PixelCopy.Request.Builder.ofWindow(root).setDestinationBitmap(bitmap).build()
                PixelCopy.request(request, context.mainExecutor) {
                    result = it.status
                    frame.countDown()
                }
            } else PixelCopy.request(checkNotNull(window), bitmap, { code ->
                result = code
                frame.countDown()
            }, Handler(Looper.getMainLooper()))
            check(frame.await(2, TimeUnit.SECONDS) && result == PixelCopy.SUCCESS) { "PixelCopy returned $result" }
            return bitmap
        }
        fun capture(name: String, dialog: Boolean = false): Bitmap {
            val view = if (dialog) modal() else root
            check(!activity.ui.cameraOpen && view.isShown && view.hasWindowFocus()) { "$name must be visible" }
            var window: Window? = null
            if (dialog) test.runOnMainSync { window = windowOf(view) }
            val bitmap = if (Build.VERSION.SDK_INT >= 34) windowFrame(window, view)
            else if (window != null) windowFrame(checkNotNull(window))
            else if (dialog) Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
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
        fun bounds(label: String, descriptionOnly: Boolean = false): android.graphics.Rect {
            val rect = android.graphics.Rect()
            var control: AccessibilityNodeInfo? = null
            await("No visible node for $label") {
                control = find(label, exact = true, descriptionOnly = descriptionOnly)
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
                    val y = root.height * if (up) .76f - .46f * progress else .30f + .46f * progress
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, root.width * .5f, y, 0)
                    root.dispatchTouchEvent(event)
                    event.recycle()
                }
                SystemClock.sleep(16)
            }
            SystemClock.sleep(280)
        }
        fun settle() = SystemClock.sleep(580)
        fun scroll(node: AccessibilityNodeInfo?): Boolean {
            if (node == null || node.packageName != context.packageName) return false
            if (node.isScrollable && node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
            return (0 until node.childCount).any { scroll(node.getChild(it)) }
        }
        fun openExtensionCenter() {
            val title = activity.getString(R.string.extensions_center)
            // A fixed number of swipes covers much less content on a shallow headset window.
            repeat(14) {
                if (button(title) != null) return click(title)
                if (scroll(activeWindow())) settle() else scrollContent(up = true)
            }
            click(title)
        }
        fun closeSheet() {
            click("关闭", true)
            await("Sheet did not release focus") { root.hasWindowFocus() }
            SystemClock.sleep(240)
        }
        fun checkPairingSheet() {
            val monitor = activity.monitor
            val original = monitor.host to monitor.port
            if (button("输入配对码", true) == null) scrollContent(up = true)
            click("输入配对码", true)
            await("Missing pairing sheet") {
                monitor.setup.active && !root.hasWindowFocus() && button("手填配对地址", true) != null
            }
            assertSecure(true)
            click("手填配对地址", true)
            fun fields(): List<AccessibilityNodeInfo> = buildList {
                fun visit(node: AccessibilityNodeInfo?) {
                    if (node == null || node.packageName != context.packageName) return
                    if (node.isVisibleToUser && node.isEditable) add(node)
                    for (i in 0 until node.childCount) visit(node.getChild(i))
                }
                visit(activeWindow())
            }
            fun fill(index: Int, value: String) {
                val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
                await("Cannot fill pairing field $index") {
                    fields().getOrNull(index)?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true
                }
            }
            await("Missing private code field") { fields().let { it.size == 3 && it.last().isPassword } }
            assertSecure(true)
            fill(0, "127.0.0.1:43210")
            await("Pairing address paste") { fields().getOrNull(1)?.text?.contains("43210") == true }
            fill(2, "01234")
            await("Incomplete pairing code accepted") { button("配对并连接", true)?.isEnabled == false }
            fill(2, "012345")
            await("Six-digit code not accepted") { button("配对并连接", true)?.isEnabled == true }
            fill(1, "43211")
            await("Code kept after address change") { button("配对并连接", true)?.isEnabled == false }
            closeSheet()
            assertSecure(false)
            check(!monitor.running && !monitor.setup.active && !monitor.setup.discovery.running)
            check(original == monitor.host to monitor.port)
        }
        fun page(value: Page) {
            if (activity.ui.page != value) click(value.title, true)
            await("Navigation did not open $value") { activity.ui.page == value }
            settle()
        }
        val fixture = (test as? DeviceChecks)?.usesFixtureWindow() == true
        // Private displays have no input method. Dispatch a realistic Android IME
        // inset only to the app window, then measure its actual controls.
        fun keyboardInsets(view: View, visible: Boolean, label: String) {
            if (Build.VERSION.SDK_INT < 30) return
            if (!fixture) {
                if (!visible) test.runOnMainSync { view.windowInsetsController?.hide(WindowInsets.Type.ime()) }
                await("IME visibility $visible at $label") {
                    view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == visible
                }
                return
            }
            val bottom = if (visible) (view.height * if (view.width > view.height) .34f else .40f).toInt() else 0
            test.runOnMainSync {
                val inset = WindowInsets.Builder(checkNotNull(view.rootWindowInsets))
                    .setInsets(WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, bottom))
                    .setVisible(WindowInsets.Type.ime(), visible).build()
                view.dispatchApplyWindowInsets(inset)
            }
            SystemClock.sleep(300)
            if (visible) await("Input control overlapped keyboard at $label") {
                val box = android.graphics.Rect()
                val button = button(label, true) ?: return@await false
                button.getBoundsInScreen(box)
                val offset = IntArray(2)
                test.runOnMainSync { view.getLocationOnScreen(offset) }
                !box.isEmpty && box.bottom <= offset[1] + view.height - bottom + 1
            }
        }
        fun hideKeyboard() {
            if (Build.VERSION.SDK_INT >= 30) {
                keyboardInsets(root, false, "发送一次")
                SystemClock.sleep(340)
            }
        }
        fun checkHeader() {
            page(Page.SETTINGS)
            val tab = bounds(Page.QUEST.title)
            val icon = bounds("模型中心", descriptionOnly = true)
            val top = capture("light-settings-top")
            scrollContent(up = true)
            settle()
            val below = capture("light-settings-scroll")
            val scrolledTab = bounds(Page.QUEST.title)
            val scrolledIcon = bounds("模型中心", descriptionOnly = true)
            check(button("模型中心") != null && scrolledTab == tab && scrolledIcon == icon) {
                "Toolbar or tab moved on scroll: $icon -> $scrolledIcon, $tab -> $scrolledTab"
            }
            check(!top.sameAs(below)) { "Settings content did not scroll" }
            top.recycle()
            below.recycle()
            scrollContent(up = false)
        }
        fun checkHelp() {
            click("网页控制", true)
            await("Web access unexpectedly started") { button("开启网页控制") != null && !activity.remote.enabled() }
            settle()
            capture("web", true).recycle()
            val before = bounds("开启网页控制")
            click("锁屏掉线")
            await("Missing expanded settings") { button("通知设置") != null }
            settle()
            check(kotlin.math.abs(bounds("开启网页控制").right - before.right) <= 2)
            capture("web-help", true).recycle()
            click("收起说明")
            settle()
            val loopback = java.net.InetAddress.getByName("127.0.0.1")
            try {
                test.runOnMainSync { activity.remote.open(loopback, 0) }
                await("Missing browser microphone grant") { find("允许浏览器麦克风") != null &&
                    activity.remote.secureAddress().startsWith("https://127.0.0.1:") }
                check(!activity.tools.webMicrophone.allowed)
                click("允许浏览器麦克风", true)
                await("Mic grant did not take effect") { activity.tools.webMicrophone.allowed }
                check(!activity.tools.webModelControl && !activity.tools.webMicrophone.active)
                click("核对证书指纹", true)
                await("Missing certificate fingerprint") { find(activity.remote.fingerprint()) != null }
                capture("web-microphone", true).recycle()
            } finally {
                test.runOnMainSync { activity.remote.close() }
            }
            await("Web grant survived close") { !activity.tools.webMicrophone.allowed && !activity.remote.enabled() }
            closeSheet()
        }
        fun swipeToCaptions() {
            val down = SystemClock.uptimeMillis()
            for (i in 0..16) {
                val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 16 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                test.runOnMainSync {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        root.width * (.92f - i * .052f), root.height * .32f, 0)
                    root.dispatchTouchEvent(event)
                    event.recycle()
                }
                SystemClock.sleep(17)
            }
            await("Swipe did not settle on captions") { activity.ui.page == Page.CAPTIONS }
            settle()
        }
        fun checkMotion(theme: String) {
            fun tab(page: Page) = android.graphics.Rect().also { area ->
                await("Missing ${page.title} tab") {
                    button(page.title, exact = true, includeSelected = true)?.getBoundsInScreen(area) != null
                }
            }
            val first = tab(Page.TEXT)
            val second = tab(Page.CAPTIONS)
            val header = bounds("模型中心", descriptionOnly = true).apply {
                left = first.left
                right = second.right
            }
            val bar = android.graphics.Rect(first).apply { union(second) }
            fun difference(a: Bitmap, b: Bitmap, area: android.graphics.Rect, tolerance: Int = 0): Int {
                var different = 0
                for (x in area.left until area.right step 3) for (y in area.top until area.bottom step 3) {
                    val one = a.getPixel(x, y)
                    val two = b.getPixel(x, y)
                    if (one != two && (tolerance == 0 || (0..16 step 8).any { shift ->
                        kotlin.math.abs((one shr shift and 255) - (two shr shift and 255)) > tolerance
                    })) different++
                }
                return different
            }
            var down = 0L
            fun touch(action: Int, x: Float, y: Float) {
                test.runOnMainSync {
                    val time = SystemClock.uptimeMillis()
                    if (action == MotionEvent.ACTION_DOWN) down = time
                    val event = MotionEvent.obtain(down, time, action, x, y, 0)
                    try { root.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                SystemClock.sleep(18)
            }
            fun drag(from: Float, to: Float, y: Float) {
                for (step in 1..12) touch(MotionEvent.ACTION_MOVE, from + (to - from) * step / 12f, y)
            }
            val before = capture("$theme-rest")
            val x = root.width * .89f
            val y = root.height * .32f
            val mid = root.width * .42f
            touch(MotionEvent.ACTION_DOWN, x, y)
            drag(x, mid, y)
            SystemClock.sleep(290)
            val half = capture("$theme-swipe")
            check(activity.ui.page == Page.TEXT) { "A preview committed the page" }
            val titleChange = difference(before, half, header)
            val barChange = difference(before, half, bar)
            check(titleChange > 55 && barChange > 100) { "Stale chrome while swiping: title=$titleChange bar=$barChange" }
            val rim = android.graphics.Rect(first.left, first.top - first.height() / 5, second.right, first.top - first.height() / 30)
            if (Build.VERSION.SDK_INT >= 33) {
                // Both adjacent pages expose plain canvas above the left part of the
                // bar. An enlarged lens would spill into this strip on a page swipe.
                check(difference(before, half, rim, tolerance = 5) < 30) { "Swiping the page lifted the navigation lens" }
            }
            half.recycle()
            drag(mid, x, y)
            touch(MotionEvent.ACTION_UP, x, y)
            settle()
            val restored = windowFrame()
            check(activity.ui.page == Page.TEXT && difference(before, restored, header) < titleChange / 2 &&
                difference(before, restored, bar) < barChange / 2) { "Reversing a swipe did not restore both bars" }
            restored.recycle()
            val start = first.exactCenterX()
            val target = second.exactCenterX()
            val row = first.exactCenterY()
            touch(MotionEvent.ACTION_DOWN, start, row)
            SystemClock.sleep(430)
            val pressed = capture("$theme-pressed")
            if (Build.VERSION.SDK_INT >= 33) {
                check(difference(before, pressed, rim, tolerance = 5) > 15) { "Press did not lift the glass beyond the resting tab" }
            }
            pressed.recycle()
            // Sample a fast drag and turn around without lifting the finger. Keep
            // compression and I/O outside the gesture so the springs can run.
            val third = tab(Page.QUEST).exactCenterX()
            val samples = mutableListOf<Bitmap>()
            fun takeStrip() {
                val frame = windowFrame()
                val top = (bar.top - bar.height() / 2).coerceAtLeast(0)
                samples += Bitmap.createBitmap(frame, 0, top, frame.width,
                    minOf(bar.height() * 2, frame.height - top))
                frame.recycle()
            }
            for (i in 1..10) {
                touch(MotionEvent.ACTION_MOVE, start + (third - start) * i / 10, row)
                if (i == 5 || i == 10) takeStrip()
            }
            drag(third, target, row)
            takeStrip()
            SystemClock.sleep(160)
            val moved = capture("$theme-scrub")
            check(difference(before, moved, header) >= titleChange / 2 && activity.ui.page == Page.TEXT) {
                "Dragging the tab did not preview the heading"
            }
            moved.recycle()
            before.recycle()
            touch(MotionEvent.ACTION_UP, target, row)
            await("Tab drag did not commit") { activity.ui.page == Page.CAPTIONS }
            settle()
            samples.forEachIndexed { i, frame ->
                File(output, "$theme-tab-$i.png").outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
                frame.recycle()
            }
            await("Captions not selected") { button(Page.CAPTIONS.title, exact = true, includeSelected = true)?.isSelected == true }
            page(Page.TEXT)
            click("发送选项")
            await("Chat menu missing") { button("翻译设置") != null }
            settle()
            capture("$theme-chat-popup", true).recycle()
            click(Page.SETTINGS.title, exact = true)
            await("Menu did not open Settings") { activity.ui.page == Page.SETTINGS && root.hasWindowFocus() }
            settle()
            val seconds = activity.chat.input.seconds
            val other = if (seconds == 3) 5 else 3
            click("每 $seconds 秒")
            fun chosen(value: Int) = button("每 $value 秒", true, includeSelected = true)?.let {
                // Compose exposes menu choices as checked and navigation tabs as selected.
                it.isSelected || it.isOn()
            }
            await("Interval menu missing") { button("每 $other 秒", true) != null }
            settle()
            capture("$theme-interval-popup", true).recycle()
            check(chosen(seconds) == true && chosen(other) == false) { "Wrong checked state in the interval menu" }
            click("每 $other 秒", true)
            await("Menu choice not applied") { activity.chat.input.seconds == other && root.hasWindowFocus() }
            settle()
            click("每 $other 秒")
            await("Interval check mark did not move") { chosen(other) == true && chosen(seconds) == false }
            click("每 $seconds 秒", true)
            await("Menu choice not restored") { activity.chat.input.seconds == seconds && root.hasWindowFocus() }
        }
        // Dispatch actual pointer sequences to our own window, including while a list is still settling.
        fun modalTouch(x: Float, y: Float, endY: Float = y, steps: Int = 1, endX: Float = x) {
            val view = modal()
            check(view.context.packageName == context.packageName)
            val origin = IntArray(2)
            test.runOnMainSync { view.getLocationOnScreen(origin) }
            val time = SystemClock.uptimeMillis()
            for (i in 0..steps) {
                val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; steps -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                test.runOnMainSync {
                    check(view.isShown && view.hasWindowFocus())
                    val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                        x - origin[0] + (endX - x) * i / steps, y - origin[1] + (endY - y) * i / steps, 0)
                    try { view.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                SystemClock.sleep(14)
            }
        }
        fun tapModal(label: String) {
            val rect = bounds(label)
            modalTouch(rect.exactCenterX(), rect.exactCenterY())
        }
        fun checkLandscapeNavigation() {
            fun checkDestinations() {
                await("Landscape navigation must expose all five tabs together") {
                    val tree = activeWindow() ?: return@await false
                    val hits = Page.entries.map {
                        val node = button(it.title, exact = true, tree = tree, includeSelected = true)
                            ?: return@await false
                        android.graphics.Rect().also(node::getBoundsInScreen)
                    }
                    val minimum = 43 * root.resources.displayMetrics.density
                    hits.all { it.height() >= minimum && it.width() >= minimum } &&
                        hits.zipWithNext().none { (a, b) -> android.graphics.Rect.intersects(a, b) }
                }
            }
            checkDestinations()
            for (tab in Page.entries) {
                page(tab)
                capture("landscape-" + tab.name.lowercase()).recycle()
            }
            if (root.height < 280 * root.resources.displayMetrics.density) {
                test.runOnMainSync { narrow.value = true }
                settle()
                checkDestinations()
                capture("narrow-landscape").recycle()
                click("更多操作", true)
                await("Narrow toolbar missing model shortcut") { button("模型中心", true) != null }
                settle()
                capture("narrow-landscape-actions", true).recycle()
                click("模型中心", true)
                await("Narrow shortcut did not open the library") { find("运行库", exact = true) != null }
                settle()
                closeSheet()
                test.runOnMainSync { narrow.value = false }
                settle()
            }
        }
        fun checkLibrary(theme: String) {
            page(Page.TRACKING)
            check(!activity.ui.cameraOpen)
            // Start from the tracking page in both a fresh install and a populated library.
            click(if (activity.models.ready(activity.ui.model)) activity.ui.model.label
                else context.getString(R.string.model_title), true)
            await("Tracking did not open the model library") { find("运行库", exact = true) != null }
            settle()
            val labels = listOf("语音翻译", "身体追踪", "运行库")
            fun tabBounds() = labels.map { label ->
                val tab = checkNotNull(button(label, exact = true, includeSelected = true)) { "Missing tab $label" }
                android.graphics.Rect().also(tab::getBoundsInScreen)
            }
            val tabs = tabBounds()
            fun selected(index: Int): Boolean {
                var node = find(labels[index], exact = true)
                while (node != null) {
                    if (node.isSelected) return true
                    node = node.parent
                }
                return false
            }
            fun verify(index: Int) {
                await("Tab ${labels[index]} is unreachable after a real touch") { selected(index) }
                SystemClock.sleep(310)
                val after = tabBounds()
                if (tabs != after) capture("$theme-tab-mismatch", true).recycle()
                check(tabs == after) { "Library hit areas moved on ${labels[index]}: $tabs → $after" }
            }
            fun tap(index: Int) {
                val rect = tabs[index]
                modalTouch(rect.exactCenterX(), rect.exactCenterY())
                verify(index)
            }
            val window = modal()
            val origin = IntArray(2)
            test.runOnMainSync { window.getLocationOnScreen(origin) }
            val x = tabs[1].exactCenterX()
            val top = tabs[0].bottom + (origin[1] + window.height - tabs[0].bottom) * .12f
            val bottom = origin[1] + window.height * .81f
            fun scroll(up: Boolean) {
                modalTouch(x, if (up) bottom else top, if (up) top else bottom, 16)
            }
            verify(1)
            capture("$theme-library-body", true).recycle()
            val speech = tabs[0]
            modalTouch(speech.exactCenterX(), speech.exactCenterY())
            if (ValueAnimator.areAnimatorsEnabled()) {
                SystemClock.sleep(145)
                capture("$theme-library-motion", true).recycle()
            }
            verify(0)
            capture("$theme-library-voice", true).recycle()
            // Expand a row so even tall screens have a real scrolling work area.
            button("本地 ")?.let {
                val rect = android.graphics.Rect().also(it::getBoundsInScreen)
                modalTouch(rect.exactCenterX(), rect.exactCenterY())
                await("File details did not open") { find("收起明细") != null }
            }
            scroll(true)
            SystemClock.sleep(260)
            capture("$theme-library-voice-bottom", true).recycle()
            scroll(false)
            tap(1)
            tap(2)
            capture("$theme-library-runtimes", true).recycle()
            scroll(true)
            SystemClock.sleep(280)
            check(find("QNN HTP") != null || find("ONNX Runtime") != null) { "Runtime list did not scroll" }
            val runtimeAtBottom = find("LiteRT", exact = true) == null
            tap(0)
            // With multiple models, one return fling may stop before the overview becomes visible.
            // The swipe followed immediately by a tap on the next tab has already been verified.
            repeat(4) {
                if (find("识别与翻译", exact = true) == null) { scroll(false); SystemClock.sleep(280) }
            }
            await("Voice overview unreachable after returning") { find("识别与翻译", exact = true) != null }
            if (theme != "reduced") {
                tapModal("运行方式")
                await("Routing options unavailable") { find("在线服务账号", exact = true) != null }
                settle()
                capture("$theme-model-routes", true).recycle()
                tapModal("在线服务账号")
                await("Provider list unavailable") { find("硅基流动") != null }
                settle()
                assertSecure(false)
                capture("$theme-model-accounts", true).recycle()
                tapModal("硅基流动")
                await("Key editor unavailable") { button("返回", true) != null && find("API 密钥") != null }
                settle()
                assertSecure(true)
                tapModal("返回")
                await("Could not leave key editor") { button("硅基流动", true) != null }
                settle()
                assertSecure(false)
                tapModal("关闭")
                await("Routing options lost after accounts") { find("运行方式", exact = true) != null }
                settle()
                tapModal("关闭")
                await("Library lost after routing") { find("运行方式", exact = true) != null }
                settle()
                verify(0)
            }
            tap(2)
            if (runtimeAtBottom) check(find("LiteRT", exact = true) == null) { "Runtime scroll position lost" }
            scroll(false)
            tap(0)
            scroll(true)
            scroll(false)
            tap(2)
            tap(1)
            // Interleave a horizontal swipe and taps much faster than the selection animation.
            val center = (top + bottom) * .5f
            modalTouch(tabs[0].exactCenterX(), center, steps = 12, endX = tabs[2].exactCenterX())
            verify(0)
            for (index in listOf(2, 1, 0, 2, 0, 1)) {
                val rect = tabs[index]
                modalTouch(rect.exactCenterX(), rect.exactCenterY())
            }
            verify(1)
            check(find("MediaPipe Full") != null) { "Last tap lost while changing categories" }
            tapModal("关闭")
            await("Library still held focus") { root.hasWindowFocus() }
            check(activity.ui.page == Page.TRACKING && !activity.ui.cameraOpen)
        }

        fun checkTranslation(socket: DatagramSocket) {
            val history = activity.chat.history
            checkSwitchRow("实时显示", "翻译", "智能拆分")
            check(button("智能拆分", exact = true)?.isOn() == false)
            click("智能拆分", exact = true)
            await("Smart split did not enable") { activity.chat.split && button("智能拆分", exact = true)?.isOn() == true }
            capture("manual-switches-on").recycle()
            click("长消息轮播")
            await("Split controls missing") { find("播放次数") != null }
            settle()
            tapModal("7 秒")
            await("Page duration did not change") { activity.chat.splitSeconds == 7 }
            tapModal("3")
            await("Cycle count did not change") { activity.chat.splitCycles == 3 }
            capture("split-options", true).recycle()
            tapModal("5 秒")
            tapModal("1")
            await("Split defaults could not be restored") { activity.chat.splitSeconds == 5 && activity.chat.splitCycles == 1 }
            closeSheet()
            click("智能拆分", exact = true)
            await("Smart split did not disable") { !activity.chat.split && button("智能拆分", exact = true)?.isOn() == false }
            click("实时显示", exact = true)
            await("Live mode did not start") { activity.chat.live }
            check(find("开启实时显示？", exact = true) == null)
            socket.soTimeout = 5000
            val update = DatagramPacket(ByteArray(1024), 1024)
            socket.receive(update)
            check(String(update.data, 0, update.length, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() } ==
                listOf("/chatbox/input", ",sTF", "第二条草稿"))
            click("实时显示", exact = true)
            await("Live mode did not end") { !activity.tools.targetLocked }
            click("发送选项")
            click("翻译设置")
            await("Missing translation options") { find("目标语言", exact = true) != null }
            settle()
            val originalToggle = activity.chat.showOriginal
            checkCompactSwitch("显示原文", originalToggle)
            click("显示原文", true)
            checkCompactSwitch("显示原文", !originalToggle)
            click("显示原文", true)
            checkCompactSwitch("显示原文", originalToggle)
            capture("manual-translation", true).recycle()
            closeSheet()
            val revision = activity.chat.revision
            val loopback = activity.osc.target
            test.runOnMainSync { check(activity.setOscTarget(OscTarget())) }
            page(Page.CAPTIONS)
            await("Missing VRChat voice setup") { button("选择 VRChat 设备", true)?.isEnabled == true }
            check(find("本机试译") == null && find("按住说话") == null && find("查看固定样例") == null)
            check(find("检查开麦") == null && button("开启头顶字幕", true) == null)
            check(activity.osc.target.endpoint == null && activity.tools.voice == null)
            capture("voice-no-target").recycle()
            val followMic = context.getString(R.string.cap_follow)
            if (find(followMic) == null) scrollContent(up = true)
            checkCompactSwitch(followMic, false)
            click(followMic)
            checkCompactSwitch(followMic, true)
            check(activity.tools.followGameMic && prefs.getBoolean("followGameMic", false))
            if (find("离线模型") == null) scrollContent(up = false)
            click("离线模型")
            await("Missing model center") { find("运行库") != null }
            settle()
            capture("model-center", true).recycle()
            closeSheet()
            scrollContent(up = true)
            await("English must be a required target") { activity.tools.captionOptions.targets == listOf("en") }
            click("语种标签")
            checkCompactSwitch("语种标签", true)
            check(activity.tools.captionOptions.labels)
            click("语种标签")
            checkCompactSwitch("语种标签", false)
            check(!activity.tools.captionOptions.labels)
            click("日语")
            await("Caption target selection") { activity.tools.captionOptions.targets == listOf("en", "ja") && find("排序") != null }
            click("显示原文")
            checkCompactSwitch("显示原文", true)
            check(activity.tools.captionOptions.showOriginal)
            click("排序")
            settle()
            capture("caption-order", true).recycle()
            click("上移")
            await("Subtitle order") { activity.tools.captionOptions.targets == listOf("ja", "en") }
            if (!root.hasWindowFocus()) closeSheet()
            check(activity.tools.voice == null && !activity.tools.targetLocked)
            test.runOnMainSync {
                check(activity.setOscTarget(loopback))
                val state = activity.tools.webRequest(org.json.JSONObject().put("action", "state"))
                val voice = state.getJSONObject("voice")
                check(voice.keys().asSequence().toSet() == setOf("active", "capturing", "inputSilenced",
                    "ticket", "caption", "preferences", "followGameMic", "gameMic", "onlineNotice"))
                check(!voice.getBoolean("inputSilenced"))
                check(!voice.getBoolean("active") && !voice.getBoolean("capturing") && voice.getString("caption").isEmpty())
                check(voice.getBoolean("followGameMic"))
                check(voice.getString("gameMic") == "OFF" && voice.getString("onlineNotice").isEmpty())
                check(!state.getBoolean("targetLocked"))
            }
            scrollContent(up = false)
            if (activity.tools.speechReady) {
                click("开启头顶字幕", true)
                await("Missing caption consent") { find("开启 VRChat 头顶字幕？") != null }
                await("Missing game mic disclosure") { find("手机持续收音。仅识别") != null }
                settle()
                capture("caption-consent", true).recycle()
                click("取消", true)
                await("Unexpected voice activation") { activity.tools.voice == null && root.hasWindowFocus() }
            }
            if (find(followMic) == null) scrollContent(up = true)
            click(followMic)
            checkCompactSwitch(followMic, false)
            check(!activity.tools.followGameMic && !prefs.getBoolean("followGameMic", true))
            page(Page.TEXT)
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
            checkCompactSwitch("实时显示", true)
            checkCompactSwitch("自动发送", false)
            check(!activity.chat.live)
            click("自动发送", exact = true)
            checkCompactSwitch("自动发送", true)
            check(find("开启语音实时显示？", exact = true) == null)
            check(find("开启语音自动发送？", exact = true) == null)
            capture("manual-voice-switches-on").recycle()
            click("实时显示", exact = true)
            checkCompactSwitch("实时显示", false)
            checkCompactSwitch("自动发送", true)
            click("自动发送", exact = true)
            checkCompactSwitch("自动发送", false)
            click("自动发送", exact = true)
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
            test.runOnMainSync { narrow.value = false }
            settle()
            hideKeyboard()
            check(activity.tools.dictation == null && activity.chat.revision == revision && activity.chat.history == history)
        }
        fun checkManual() {
            check(!activity.chat.input.telemetry && !activity.monitor.running)
            val original = activity.osc.target
            test.runOnMainSync { check(activity.setOscTarget(OscTarget())) }
            type("未设置目标也能先编辑")
            await("No destination action") { button("OSC 目标")?.isEnabled == true }
            check(button("选择设备")?.isEnabled == true)
            test.runOnMainSync { check(!activity.chat.send(Delivery.POST)) }
            capture("manual-no-target").recycle()
            DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { socket ->
                test.runOnMainSync { check(activity.setOscTarget(OscTarget("", socket.localPort))) }
                click("OSC 目标")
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
                settle()
                check(editor()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                keyboardInsets(root, true, "发送一次")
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
                click("填入游戏草稿")
                receive(",sFF")
                check(activity.chat.input.plain == message && activity.chat.history.isEmpty())
                // UDP can arrive before the popup exit and the next Compose frame.
                await("Draft popup did not close") { root.hasWindowFocus() && find("填入游戏草稿") == null }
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
                await("Keyboard send did not consume draft") {
                    activity.chat.input.plain.isEmpty() && find("0 / 144", exact = true) != null &&
                        editor()?.text?.contains(message) != true
                }
                check(activity.chat.revision == beforePost + 1)
                check(find("公开发送一次？") == null)
                type(message)
                click("发送一次")
                receive(",sTF")
                await("Button send did not consume draft") {
                    activity.chat.input.plain.isEmpty() && activity.chat.output.startsWith("已发送一次") &&
                        find("0 / 144", exact = true) != null
                }
                check(find("公开发送一次？") == null)
                test.runOnMainSync { check(!activity.chat.send(Delivery.POST)) }
                type("第二条草稿")
                check(!prefs.all.containsValue("第二条草稿"))
                check(activity.chat.history.map { it.text } == listOf(message, message))
                check(activity.chat.history.map { it.id }.distinct().size == 2)
                hideKeyboard()
                await("The history bubble must expose a Copy action") {
                    button(message, true)?.actionList?.any { it.label?.toString() == "复制" } == true
                }
                page(Page.SETTINGS)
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
                // The checked menu item and the anchor have the same label. Wait for the
                // popup to give up focus before tapping the anchor again, without a fixed delay.
                await("Broadcast interval did not change") {
                    activity.chat.input.seconds == other && root.hasWindowFocus() &&
                        button("每 $other 秒", true) != null && find("每 $seconds 秒", exact = true) == null
                }
                click("每 $other 秒")
                click("每 $seconds 秒", exact = true)
                await("Broadcast interval did not reset") {
                    activity.chat.input.seconds == seconds && root.hasWindowFocus() &&
                        button("每 $seconds 秒", true) != null && find("每 $other 秒", exact = true) == null
                }
                click("常用语")
                val phrase = "马上回来 🌍"
                await("Phrase editor") { editor() != null }
                val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, phrase) }
                check(editor()?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true)
                click("保存常用语")
                await("Phrase not saved") { activity.tools.phrases.items == listOf(phrase) }
                check(PhraseStore(prefs).items == listOf(phrase))
                settle()
                closeSheet()
                page(Page.TEXT)
                val revision = activity.chat.revision
                // Keep the existing LazyRow on screen while switching away from
                // its original destination, then tap once after setting a new one.
                await("Missing phrase strip") { button(phrase, true) != null }
                test.runOnMainSync { check(activity.setOscTarget(OscTarget())) }
                settle()
                DatagramSocket(0, InetAddress.getByName(LOCAL_OSC_HOST)).use { next ->
                    next.soTimeout = 2500
                    test.runOnMainSync { check(activity.setOscTarget(OscTarget(LOCAL_OSC_HOST, next.localPort))) }
                    settle()
                    click(phrase)
                    val packet = DatagramPacket(ByteArray(1024), 1024)
                    next.receive(packet)
                    check(String(packet.data, 0, packet.length, Charsets.UTF_8).split('\u0000').filter(String::isNotEmpty) ==
                        listOf("/chatbox/input", ",sTF", phrase))
                    await("Phrase did not finish") { !activity.chat.locked }
                }
                test.runOnMainSync { check(activity.setOscTarget(OscTarget(LOCAL_OSC_HOST, socket.localPort))) }
                check(activity.chat.history.map { it.text } == listOf(message, message, phrase))
                check(activity.chat.input.plain == "第二条草稿" && activity.chat.revision == revision)
                SystemClock.sleep(420)
                capture("manual-history").recycle()
                checkTranslation(socket)
                page(Page.QUEST)
                click("广播模板", true)
                await("Template missing") { find("默认模板") != null }
                check(!activity.chat.input.telemetry) { "Browsing took ownership of an editor" }
                settle()
                capture("template").recycle()
                click("只显示心率", exact = true)
                await("Heart template did not apply") { activity.chat.input.template == HEART_TEMPLATE }
                click("全部显示", exact = true)
                await("Full template did not apply") { activity.chat.input.template == FULL_TEMPLATE }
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
                page(Page.TEXT)
                await("Manual switch failed") { activity.chat.input.telemetry && find("发送选项") != null }
                check(activity.chat.input.plain == "第二条草稿" && editor()?.text?.contains("第二条草稿") == true) {
                    "Lost unsent text: " + activity.chat.input.plain.length + " units, field=" + editor()?.text?.length
                }
                click("发送选项")
                click("清空草稿")
                await("Clear failed") { !activity.chat.input.telemetry && activity.chat.input.plain.isEmpty() && find("0 / 144") != null }
                test.runOnMainSync { check(activity.setOscTarget(original)) }
            }
        }
        try {
            test.runOnMainSync {
                activity.requestedOrientation = if (landscapeOnly) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                activity.setContent {
                    val config = Configuration(LocalConfiguration.current)
                    val nightMode = if (dark.value) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                    config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
                    CompositionLocalProvider(LocalConfiguration provides config,
                        LocalActivityResultRegistryOwner provides (picker ?: activity)) {
                        Box(if (narrow.value) Modifier.widthIn(max = 320.dp) else Modifier) { ToolboxContent(activity) }
                    }
                }
            }
            if (extensionInstall) {
                val tools = activity.tools
                val packages = tools.extensionPackages
                await("Extension inventory", 15_000) { root.hasWindowFocus() && !packages.busy }
                check(tools.extensions.packages.isEmpty())
                val source = io.pocketosc.extensions.POCKETOSC_CATALOG
                check(tools.extensionIndexes.sources() == listOf(source))
                io.pocketosc.extensions.FileExtensionIndexCache(activity.cacheDir).remove(source)
                test.runOnMainSync { activity.ui.page = Page.SETTINGS }
                settle()
                openExtensionCenter()
                click(activity.getString(R.string.extensions_browse), true)
                await("Catalog not loaded", 60_000) { find(activity.getString(R.string.extensions_filter)) != null }
                settle()
                fun action(resource: Int) {
                    val label = activity.getString(resource)
                    repeat(6) {
                        if (button(label, true)?.isEnabled == true) return click(label, true)
                        if (scroll(activeWindow())) settle() else SystemClock.sleep(100)
                    }
                    click(label, true)
                }
                capture("extensions-online-catalog", true).recycle()
                action(R.string.extensions_catalog_install)
                await("One-click install started") { packages.busy || packages.notice != null }
                await("One-click install finished", 300_000) { !packages.busy }
                check(packages.notice == io.pocketosc.extensions.InstallationNotice.INSTALLED) { "${packages.notice}" }
                val installed = tools.extensions.packages.single()
                check(packages.available(installed) && installed.identity?.origin == source)
                check(!tools.extensionRoutes.hasSelection)
                settle()
                capture("extensions-online-installed", true).recycle()
                action(R.string.extensions_use_speech)
                await("Route selected") { tools.extensionRoutes.speech.extensionId == installed.routeId }
                settle()
                action(R.string.extensions_remove)
                settle()
                action(R.string.action_delete)
                await("In-app removal", 15_000) { !packages.busy && tools.extensions.packages.isEmpty() }
                check(!packages.files.directory(installed.routeId).exists() && !tools.extensionRoutes.hasSelection)
                closeSheet()
                return
            }
            if (extensionLayout) {
                val sheet = ExtensionLayoutFixture(activity)
                try {
                    await("Extension inventory", 15_000) { root.hasWindowFocus() && !activity.tools.extensionPackages.busy }
                    sheet.install()
                    await("Extension update badge") { sheet.updateVisible() }
                    fun expect(title: Int) = await("Missing " + activity.getString(title)) {
                        find(activity.getString(title)) != null
                    }
                    for (theme in listOf("light", "dark")) {
                        test.runOnMainSync {
                            dark.value = theme == "dark"
                            activity.ui.page = Page.SETTINGS
                            activity.tools.setAppearance(mode = theme, reduce = theme == "dark")
                        }
                        settle()
                        openExtensionCenter()
                        expect(R.string.extensions_filter)
                        settle()
                        capture("extensions-$theme-catalog", true).recycle()
                        val filter = activity.getString(R.string.extensions_filter)
                        click(filter, true)
                        expect(R.string.extensions_speech)
                        settle()
                        capture("extensions-$theme-filter", true).recycle()
                        // The runtime filter also has a LAN button. Close it before selecting the tab.
                        click(filter, true)
                        await("Close extension filters") { find(activity.getString(R.string.extensions_speech)) == null }
                        click(activity.getString(R.string.extensions_lan), true)
                        expect(R.string.extensions_discover_lan)
                        settle()
                        capture("extensions-$theme-lan", true).recycle()
                        click(activity.getString(R.string.extensions_manage), true)
                        expect(R.string.extensions_import)
                        settle()
                        capture("extensions-$theme-installed", true).recycle()
                        closeSheet()
                        check(!activity.tools.lanExtensionDiscovery.running)
                    }
                    sheet.remove()
                    await("Extension badge did not clear") { !sheet.updateVisible() }
                    return
                } finally {
                    sheet.close()
                }
            }
            if (benchmark == "localized") {
                await("Local inventory", 90_000L) { root.hasWindowFocus() && !activity.tools.components.checking }
                val sheet = BenchmarkChecks(test, activity, checkNotNull(picker), ::activeWindow,
                    click = { click(it, true) }, capture = { capture(it, true).recycle() })
                val label = activity.getString(R.string.bench_title)
                for (theme in listOf("light", "dark")) {
                    test.runOnMainSync { dark.value = theme == "dark"; activity.ui.page = Page.SETTINGS }
                    settle()
                    repeat(3) { if (button(label, true) == null) scrollContent(true) }
                    click(label, true)
                    await("Localized benchmark window", timeoutMs = 18_000L) {
                        !root.hasWindowFocus() && button(activity.getString(R.string.action_close), true) != null &&
                            (find(activity.getString(R.string.bench_intro)) != null ||
                                find(activity.getString(R.string.bench_empty)) != null)
                    }
                    settle()
                    assertSecure(false)
                    sheet.localized(theme)
                    click(activity.getString(R.string.action_close), true)
                    await("Localized sheet did not close") { root.hasWindowFocus() }
                    assertSecure(false)
                }
                return
            }
            if (trackingUi) {
                await("Visible window") { root.hasWindowFocus() && root.height > root.width }
                await("Tracking inventory", timeoutMs = 90_000) { !activity.tools.components.checking }
                test.runOnMainSync { check(activity.setOscTarget(OscTarget())) }
                page(Page.TRACKING)
                val ui = activity.ui
                val modes = activity.resources.getStringArray(R.array.point_modes)
                val names = activity.resources.getStringArray(R.array.tracker_names)
                fun choosePoints(index: Int) {
                    repeat(2) { if (button("追踪点", true) == null) scrollContent(true) }
                    click("追踪点", true)
                    await("Missing tracker selector") { !root.hasWindowFocus() && button(modes[index], true) != null }
                    settle()
                    tapModal(modes[index])
                    await("Tracker choice") {
                        if (index == 4) find("自定义追踪点", exact = true) != null else root.hasWindowFocus()
                    }
                    settle()
                }
                check(names.size == 8 && modes.size == 5 && ui.points == 5)
                choosePoints(0)
                check(ui.points == 1 && ui.selection.mask() == 1 && !ui.cameraOpen)
                capture("tracking-waist").recycle()
                choosePoints(4)
                fun toggle(id: Int, before: Boolean) {
                    val label = "$id  ·  ${names[id - 1]}"
                    checkCompactSwitch(label, before)
                    click(label, true)
                    checkCompactSwitch(label, !before)
                }
                for (id in 1..5) toggle(id, true)
                await("An empty mask must be rejected") { button("保存选择")?.isEnabled == false }
                toggle(7, false)
                toggle(8, false)
                await("Elbows unavailable") { button("保存选择 · 2 点")?.isEnabled == true }
                settle()
                capture("tracking-elbows", true).recycle()
                tapModal("保存选择 · 2 点")
                await("Elbows not saved") { root.hasWindowFocus() && ui.points == 0 && ui.customMask == 192 }
                settle()
                check(prefs.getString("trackingPoints", "") == "0" && prefs.getInt("trackerMask", 0) == 192)
                choosePoints(3)
                check(ui.points == 6 && ui.customMask == 192)
                choosePoints(4)
                toggle(8, true)
                closeSheet()
                check(ui.points == 6 && ui.customMask == 192)
                choosePoints(4)
                click("保存选择 · 2 点")
                await("Saved custom selection not restored") { root.hasWindowFocus() && ui.selection.mask() == 192 }
                settle()
                capture("tracking-custom").recycle()
                click("面部捕捉", true)
                await("Face mode not saved") { ui.faceMode && prefs.getBoolean("faceMode", false) }
                settle()
                await("Holistic device picker missing", timeoutMs = 15_000) { button("Holistic · CPU", true) != null }
                check(find("GLR · GPU") == null && find("Holistic · NPU") == null)
                click("Holistic · CPU", true)
                await("Basic device not saved") { prefs.getString("holisticDevice", null) == "CPU" }
                settle()
                capture("tracking-face").recycle()
                check(!ui.enhancedFace)
                click("增强 · 吐舌", true)
                await("Enhanced mode not selected") {
                    ui.enhancedFace && prefs.getBoolean("enhancedFace", false) && ui.cameraModel == "face-glr"
                }
                settle()
                click("GLR · CPU", true)
                await("GLR device not saved") { prefs.getString("glrDevice", null) == "CPU" }
                click("Holistic · GPU", true)
                await("Changing Holistic disturbed GLR") {
                    prefs.getString("holisticDevice", null) == "GPU" && prefs.getString("glrDevice", null) == "CPU"
                }
                settle()
                capture("tracking-glr").recycle()
                test.runOnMainSync {
                    val state = activity.tools.webRequest(org.json.JSONObject().put("action", "state"))
                    check(state.getBoolean("enhancedFace") && state.getInt("model") == 4)
                    check(state.getString("holisticDevice") == "GPU" && state.getString("glrDevice") == "CPU")
                    check(!state.has("faceSpeed") && state.getBoolean("glrNpu") == activity.models.glrNpu)
                    val change = org.json.JSONObject().put("action", "faceDevice").put("faceMode", true)
                        .put("enhancedFace", true).put("model", "face-glr").put("previous", "CPU").put("device", "GPU")
                    check(!activity.tools.webRequest(change).has("error"))
                    check(prefs.getString("glrDevice", null) == "GPU")
                    check(runCatching { activity.tools.webRequest(change) }.exceptionOrNull() is IllegalArgumentException)
                    check(state.getJSONArray("downloads").getJSONObject(4).getString("id") == "face-glr")
                    check(!ui.cameraOpen && ui.faceBackend.isEmpty())
                }
                if (activity.models.glrNpu) {
                    check(button("GLR · NPU", true) != null)
                    if (activity.models.glrNpuReady) {
                        click("GLR · NPU", true)
                        await("NPU was not selected") {
                            prefs.getString("glrDevice", null) == "NPU" && prefs.getString("holisticDevice", null) == "GPU"
                        }
                        settle()
                        capture("tracking-glr-npu").recycle()
                        test.runOnMainSync {
                            val state = activity.tools.webRequest(org.json.JSONObject().put("action", "state"))
                            check(state.getBoolean("glrNpuReady") && state.getString("glrDevice") == "NPU")
                            if (activity.models.glr.installed) check(activity.tools.npuRuntimeInUse("qnn"))
                        }
                    } else if (activity.tools.components["qnn"].canDownload) {
                        click("GLR · NPU", true)
                        await("No download confirmation") { !root.hasWindowFocus() }
                        settle()
                        capture("tracking-optional-qnn", true).recycle()
                        click("返回", true)
                        await("Download review changed device") {
                            root.hasWindowFocus() && prefs.getString("glrDevice", null) == "GPU"
                        }
                    }
                } else check(find("GLR · NPU") == null)
                click("轻量", true)
                await("Basic mode not restored") { !ui.enhancedFace && !prefs.getBoolean("enhancedFace", true) }
                settle()
                check(ui.nativeFace && !ui.expressions)
                if (activity.models.glrNpuReady) {
                    check(prefs.getString("glrDevice", null) == "NPU" && find("GLR · NPU") == null)
                    click("增强 · 吐舌", true)
                    await("GLR preference lost on profile change") {
                        ui.enhancedFace && ui.faceDevices.glr == io.pocketosc.pose.FaceDevice.NPU
                    }
                    click("GLR · GPU", true)
                    await("NPU runtime still pinned after switching to GPU") {
                        prefs.getString("glrDevice", null) == "GPU" && !activity.tools.npuRuntimeInUse("qnn")
                    }
                    click("轻量", true)
                    await("Basic mode not restored after NPU check") { !ui.enhancedFace }
                    settle()
                }
                click("VRChat 原生面部捕捉", true)
                await("Native group was not disabled") { !ui.nativeFace && !prefs.getBoolean("nativeFace", true) }
                click("VRCFT v2 兼容", true)
                await("Legacy group was not enabled") { ui.expressions && prefs.getBoolean("faceExpressions", false) }
                click("手指弯曲和握拳", true)
                await("Face preference was lost") { !ui.faceHands && !prefs.getBoolean("faceHands", true) }
                test.runOnMainSync {
                    fun state() = activity.tools.webRequest(org.json.JSONObject().put("action", "state"))
                    val face = state()
                    check(face.getBoolean("faceMode") && !face.getBoolean("hands") && face.getBoolean("expressions"))
                    check(!face.getBoolean("nativeFace"))
                    check(face.getInt("faceVisible") == 0 && face.getJSONArray("faceMeters").length() == 8)
                    check(face.getString("neutral") == "OFF" && !face.getBoolean("cameraOpen"))
                    fun reject(request: String) {
                        val failure = runCatching { activity.tools.webRequest(org.json.JSONObject(request)) }.exceptionOrNull()
                        check(failure is IllegalArgumentException) { "Expected rejection for $request, got $failure" }
                    }
                    reject("""{"action":"points","points":1}""")
                    reject("""{"action":"faceNeutral","previous":"OFF"}""")
                    reject("""{"action":"faceProfile","previous":true,"enhancedFace":true}""")
                    reject("""{"action":"faceProfile","previous":false,"enhancedFace":3}""")
                    reject("""{"action":"faceDevice","faceMode":true,"model":"face-holistic","previous":"GPU","device":"VULKAN"}""")
                    reject("""{"action":"faceDevice","faceMode":true,"model":"face-glr","previous":"GPU","device":"CPU"}""")
                    reject("""{"action":"faceDevice","faceMode":true,"model":"other","previous":"GPU","device":"CPU"}""")
                    val removed = activity.tools.webRequest(org.json.JSONObject().put("action", "faceSpeed"))
                    check(removed.has("error"))
                    reject("""{"action":"trackingMode","faceMode":false,"previous":false}""")
                    check(ui.faceMode && !ui.cameraOpen && !ui.active)
                    dark.value = true
                    narrow.value = true
                }
                settle()
                capture("tracking-face-dark-narrow").recycle()
                click("全身追踪", true)
                await("Body mode missing") { !ui.faceMode && ui.selection.mask() == 192 }
                settle()
                capture("tracking-custom-dark-narrow").recycle()
                test.runOnMainSync {
                    for (mask in listOf(0, -1, 256, 1.5, "1", true)) {
                        val q = org.json.JSONObject().put("action", "points").put("points", 0).put("mask", mask)
                        val thrown = runCatching { activity.tools.webRequest(q) }.exceptionOrNull()
                        check(thrown is IllegalArgumentException) { "Invalid mask $mask" }
                    }
                    val state = activity.tools.webRequest(org.json.JSONObject().put("action", "state"))
                    check(state.getInt("selectedMask") == 192 && !state.getBoolean("faceMode") && !state.getBoolean("hands"))
                    check(!ui.cameraOpen && !ui.active && !prefs.getBoolean("faceMode", true))
                }
                return
            }
            if (gallery) {
                await("Visible window") { root.hasWindowFocus() && root.height > root.width }
                await("Gallery inventory", timeoutMs = 90_000) { !activity.tools.components.checking }
                fun selected(tab: Page) = button(activity.getString(tab.label), exact = true, includeSelected = true)?.isSelected == true
                test.runOnMainSync { check(activity.setOscTarget(OscTarget())) }
                for (theme in listOf("light", "dark")) {
                    test.runOnMainSync { dark.value = theme == "dark" }
                    for (page in Page.entries) {
                        test.runOnMainSync { activity.ui.page = page }
                        SystemClock.sleep(730)
                        await("Gallery selection $page in $theme") { selected(page) }
                        capture(theme + "-" + page.name.lowercase()).recycle()
                        if (page == Page.TRACKING) {
                            test.runOnMainSync {
                                activity.setFaceMode(true)
                                activity.selectFaceModel(true)
                            }
                            await("Enhanced face page missing in $theme") {
                                find("GLR · GPU", exact = true) != null && button("GLR · CPU", exact = true) != null
                            }
                            settle()
                            capture("$theme-face").recycle()
                            test.runOnMainSync { activity.setFaceMode(false) }
                        }
                    }
                    test.runOnMainSync { check(activity.setOscTarget(OscTarget(LOCAL_OSC_HOST))) }
                }
                test.runOnMainSync { narrow.value = true }
                for (page in Page.entries) {
                    test.runOnMainSync { activity.ui.page = page }
                    SystemClock.sleep(540)
                    await("Narrow gallery selection $page") { selected(page) }
                    capture("narrow-" + page.name.lowercase()).recycle()
                }
                return
            }

            await("Default text page missing") {
                activity.ui.page == Page.TEXT && editor() != null && button(Page.QUEST.title) != null
            }
            assertSecure(false)
            if (benchmark != null) {
                await("Model inventory unavailable", timeoutMs = 90_000) { !activity.tools.components.checking }
                page(Page.SETTINGS)
                click("性能测试", true)
                settle()
                assertSecure(false)
                BenchmarkChecks(test, activity, checkNotNull(picker), ::activeWindow,
                    click = { click(it, true) }, capture = { capture(it, true).recycle() })
                    .run(benchmark)
                closeSheet()
                if (benchmark == "tracking") {
                    page(Page.TRACKING)
                    click(activity.ui.model.label, true)
                    await("No test shortcut") { button("测速", true) != null }
                    settle()
                    click("测速", true)
                    await("Test shortcut did not open the selected model") {
                        find("MediaPipe Full", exact = true) != null && button("选择全身照", true) != null
                    }
                    settle()
                    capture("tracking-shortcut", true).recycle()
                    click("关闭", true)
                    await("Library lost after test") { button("运行库", true) != null }
                    settle()
                    closeSheet()
                }
                return
            }
            if (releaseCheck) {
                // Explicit opt-in only. This reaches public GitHub, never opens a browser or APK.
                page(Page.SETTINGS)
                repeat(3) { if (button("检查更新", true) == null) scrollContent(true) }
                capture("check-updates").recycle()
                click("检查更新", true)
                await("Missing update sheet") { find("应用更新", exact = true) != null }
                val labels = listOf(R.string.update_ahead, R.string.update_current, R.string.update_available,
                    R.string.update_limited, R.string.update_timeout, R.string.update_network,
                    R.string.update_unpublished, R.string.update_invalid)
                var status: Int? = null
                await("GitHub did not respond", timeoutMs = 52_000) {
                    status = labels.firstOrNull { find(context.getString(it), exact = true) != null }
                    status != null
                }
                settle()
                capture("update-result", true).recycle()
                check(find(BuildConfig.VERSION_NAME, exact = true) != null)
                check(status in labels.take(3)) { "Could not verify live release: ${status?.let(context::getString)}" }
                check((button(context.getString(R.string.update_open)) == null) == (status == R.string.update_ahead))
                test.sendStatus(1, Bundle().apply {
                    putString("releaseStatus", context.resources.getResourceEntryName(checkNotNull(status)))
                })
                closeSheet()
                return
            }
            if (picker != null) {
                val library = activity.tools.components
                val empty = engineSetup == "empty"
                val archive = checkNotNull(library.engineArchive)
                val file = File(context.cacheDir, "engine-fixture.zip")
                val hosted = archive.url != null
                await("Engine setup inventory", 90_000) { !library.checking }
                val speech = activity.tools.offline.speechBackend
                fun revealButton(label: String) {
                    settle()
                    if (button(label, true) != null) return
                    check(scroll(activeWindow()))
                    settle()
                }
                fun checkLicense() {
                    val license = "QNN 2.53.0 · AI Stack License"
                    revealButton(license)
                    click(license, true)
                    await("License first page") { find("$license · 1 / 3") != null }
                    settle()
                    capture("qnn-license", true).recycle()
                    click("放大", true)
                    await("License zoom") { find("150%", exact = true) != null }
                    for (number in 2..3) {
                        click("下一页", true)
                        await("License page $number") { find("$license · $number / 3") != null }
                        check(find("150%", exact = true) != null)
                    }
                    click("上一页", true)
                    await("License page back") { find("$license · 2 / 3") != null }
                    click("缩小", true)
                    await("License original scale") { find("100%", exact = true) != null }
                    click("关闭", true)
                    await("License viewer did not return to quote") { button("下载", true)?.isEnabled == true }
                    settle()
                }
                if (engineSetup == "qnn") {
                    check(hosted && speech.qnn && library[speech.component].installed && !library[speech.component].ready)
                    val missing = library.catalog.plan(speech.component).filterNot { library[it].installed }
                    check(missing.all { it == QNN_ASR_RUNTIME || it == "onnx" || it == "qnn" || it.startsWith("qnn-v") })
                    check(missing.any { it == "qnn" || it.startsWith("qnn-v") })
                    click("切换到语音输入", true)
                    click("离线语音模型", true)
                    await("No QNN setup") { button("下载", true)?.isEnabled == true }
                    checkLicense()
                    check(library.requested.isEmpty())
                    click("下载", true)
                    await("QNN runtime installation failed", 300_000) {
                        check(library[speech.component].error.isEmpty()) { library[speech.component].error }
                        library[speech.component].ready && library.requested.isEmpty()
                    }
                    check(picker.launches == 0 && activity.tools.dictation == null && activity.tools.voice == null)
                    return
                }
                check(!library[GGUF_RUNTIME].installed && library[MT_COMPONENT].installed != empty)
                val startDisk = library.disk
                if (empty) {
                    check(startDisk == 0L)
                    ComponentChecks.checkWebEstimates(activity.tools)
                }
                fun checkLightweight() {
                    check(!activity.ui.cameraOpen && activity.tools.voice == null && activity.tools.dictation == null)
                    check(library.disk == startDisk && library.requested.isEmpty())
                    check(File("/proc/self/maps").useLines { lines ->
                        lines.none { "/libpocketosc_mt.so" in it || "/libpocketosc_qnn_asr.so" in it }
                    })
                }
                DatagramSocket(0, InetAddress.getByName(LOCAL_OSC_HOST)).use { socket ->
                    socket.soTimeout = 4000
                    test.runOnMainSync { check(activity.setOscTarget(OscTarget(LOCAL_OSC_HOST, socket.localPort))) }
                    settle()
                    type("无需模型也能直接发送")
                    click("发送一次", true)
                    val packet = DatagramPacket(ByteArray(1024), 1024)
                    socket.receive(packet)
                    val data = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    check(data.startsWith("/chatbox/input") && "无需模型也能直接发送" in data)
                    await("Text send did not finish") { !activity.chat.locked && activity.chat.input.plain.isEmpty() }
                }
                checkLightweight()
                type("保留我的草稿")
                page(Page.SETTINGS)
                click("翻译设置", true)
                click("需要离线翻译模型", true)
                val choose = if (empty) "选择 ZIP 并下载" else "选择 ZIP"
                if (hosted) {
                    await("Missing direct download") { button("下载", true)?.isEnabled == true }
                    settle()
                    val tree = activeWindow()
                    check(find(archive.name, tree) == null && find("导入 ZIP", tree) == null && find(choose, tree) == null)
                    check(find("PocketOSC · GGUF", tree) != null && find("本次下载", tree) != null)
                    capture("engine-online-$engineSetup", true).recycle()
                    checkLightweight()
                    if (engineSetup == "online") {
                        check(library.missingEngines(listOf(MT_COMPONENT)) == listOf(GGUF_RUNTIME))
                        click("下载", true)
                        await("Online setup failed", 120_000) {
                            check(library[MT_COMPONENT].error.isEmpty()) { library[MT_COMPONENT].error }
                            library[MT_COMPONENT].ready && root.hasWindowFocus()
                        }
                        check(library.disk == startDisk + library.catalog[GGUF_RUNTIME].installedBytes)
                        check(picker.launches == 0 && activity.chat.input.plain == "保留我的草稿")
                        return
                    }
                    revealButton("文件明细")
                    click("文件明细", true)
                    revealButton("导入 ZIP")
                    click("导入 ZIP", true)
                } else check(engineSetup != "online")
                await("Missing runtime selection prompt") { button(choose, true)?.isEnabled == true }
                settle()
                capture("engine-${engineSetup}-quote", true).recycle()
                check(find(archive.name, exact = true) != null)
                check(find("PocketOSC · GGUF") != null)
                if (!empty) check(find("0 B", exact = true) != null && find("已安装的文件会直接复用。") != null)
                click(choose, true)
                await("Cancel did not preserve prompt") { picker.launches == 1 && button(choose, true)?.isEnabled == true }
                checkLightweight()
                if (empty) {
                    click("返回", true)
                    await("Could not dismiss setup") { root.hasWindowFocus() }
                    page(Page.TEXT)
                    check(activity.chat.input.plain == "保留我的草稿")
                    checkLightweight()

                    // Each entry point must explain only its own requirements. Never
                    // request mic or camera permission just to look at download costs.
                    fun quote(name: String, title: String, ids: List<String>) {
                        val plan = ids.flatMap(library.catalog::plan).distinct()
                        val archiveNeeded = library.missingEngines(ids).isNotEmpty()
                        await("Missing $name estimate") {
                            find(title, exact = true) != null &&
                                button(if (archiveNeeded && !hosted) "选择 ZIP 并下载" else "下载", true)?.isEnabled == true
                        }
                        settle()
                        capture("engine-empty-$name", true).recycle()
                        val tree = activeWindow()
                        for (id in (plan + MT_COMPONENT + speech.component + GGUF_RUNTIME + QNN_ASR_RUNTIME).distinct()) {
                            val component = library.catalog.components.firstOrNull { it.id == id } ?: continue
                            check((find(component.title, tree, exact = true) != null) == (id in plan)) {
                                "Unexpected component list for $name at $id"
                            }
                        }
                        check((find(archive.name, tree, exact = true) != null) == (archiveNeeded && !hosted))
                        checkLightweight()
                    }
                    click("切换到语音输入", true)
                    click("离线语音模型", true)
                    quote("speech", "准备语音识别", listOf(speech.component))
                    if (hosted && speech.qnn) checkLicense()
                    click("返回", true)
                    click("切换到键盘", true)
                    hideKeyboard()
                    page(Page.CAPTIONS)
                    click("准备离线模型", true)
                    quote("captions", "准备头顶字幕", listOf(speech.component, MT_COMPONENT))
                    click("其他模型和在线服务", true)
                    await("Alternative models missing") { find("运行库", exact = true) != null }
                    closeSheet()
                    page(Page.TRACKING)
                    click("选择姿态模型", true)
                    await("Tracking library missing") { find("MediaPipe Full", exact = true) != null }
                    click("下载", true)
                    quote("tracking", activity.ui.model.label, listOf(activity.ui.model.componentId))
                    click("返回", true)
                    await("Body tab missing after cancellation") { find("运行库", exact = true) != null }
                    closeSheet()
                    page(Page.SETTINGS)
                    click("性能测试", true)
                    await("Missing empty benchmark state") { find(activity.getString(R.string.bench_empty)) != null }
                    settle()
                    check(find("组合测试") == null && find("Qwen3") == null && find("Hy-MT") == null &&
                        find("MediaPipe") == null && find("开始测试") == null)
                    check(button("模型中心", true)?.isEnabled == true)
                    capture("engine-empty-benchmarks", true).recycle()
                    closeSheet()
                    checkLightweight()
                    page(Page.TEXT)
                    check(picker.launches == 1 && activity.chat.input.plain == "保留我的草稿")
                    checkLightweight()
                    return
                }
                check(file.length() == archive.bytes) { "Stage the matching engine ZIP first" }
                picker.selection(null) {
                    click(choose, true)
                    await("Wrong file was not rejected") { find("无法读取或校验运行库包。") != null }
                    settle()
                    capture("engine-invalid", true).recycle()
                }
                checkLightweight()
                picker.selection(file) {
                    click(choose, true)
                    await("Runtime import failed", 20_000) { library[MT_COMPONENT].ready && root.hasWindowFocus() }
                }
                check(library[GGUF_RUNTIME].installed && library.requested.isEmpty())
                check(library.disk == startDisk + library.catalog[GGUF_RUNTIME].installedBytes)
                check(activity.chat.input.plain == "保留我的草稿" && activity.tools.offline.speechBackend == speech)
                val qnn = library.runtimes.firstOrNull { it.id == QNN_ASR_RUNTIME }
                if (qnn != null) {
                    check(!library[qnn.id].installed)
                    kotlinx.coroutines.runBlocking { check(library.installWithEngineFile(listOf(qnn.id)) { file.inputStream() }) }
                    await("QNN adapter import failed", 20_000) { library[qnn.id].ready && library.requested.isEmpty() }
                    check(library.disk == startDisk + library.catalog[GGUF_RUNTIME].installedBytes + qnn.installedBytes)
                }
                check(file.delete())
                return
            }
            if (modelDevices) {
                val models = activity.tools.offline
                await("Model inventory unavailable", timeoutMs = 90_000) { !activity.tools.components.checking }
                check(models.textReady(TextModel.STANDARD))
                check(models.textDevice == GgufDevice.CPU && models.textModel == TextModel.STANDARD)
                val target = if (models.npuSupported) GgufDevice.HEXAGON else GgufDevice.VULKAN
                check(target in models.devices)
                page(Page.TRACKING)
                val entry = if (activity.models.ready(activity.ui.model)) activity.ui.model.label
                    else activity.getString(R.string.model_title)
                click(entry, true)
                await("Model center missing") { find("运行库", exact = true) != null }
                settle()
                tapModal("语音翻译")
                settle()
                capture("active-pack", true).recycle()
                tapModal("文字翻译 · CPU")
                await("Did not jump to translation model") { button(target.label, true) != null }
                settle()
                check((button("GPU", true) != null) == models.gpuSupported)
                check((button("NPU", true) != null) == models.npuSupported)
                capture("device-cpu", true).recycle()
                tapModal(target.label)
                if (models.npuSupported && !models.npuReady) {
                    val library = activity.tools.components
                    val addon = checkNotNull(models.npuDownloadId)
                    await("Missing NPU download quote") {
                        button("下载", true)?.isEnabled == true && find(library.catalog[addon].title, exact = true) != null
                    }
                    settle()
                    check(find("本次下载") != null && find("选择 ZIP") == null && !models.switching)
                    capture("device-npu-download", true).recycle()
                    click("返回", true)
                    await("NPU cancellation did not restore selector") { button(target.label, true) != null }
                    check(models.textDevice == GgufDevice.CPU && !models.npuReady && library.requested.isEmpty())
                    closeSheet()
                    return
                }
                await("No compatibility check") { button("取消", true) != null && models.checkingModel.isNotEmpty() }
                check(models.textDevice == GgufDevice.CPU)
                capture("device-check", true).recycle()
                tapModal("取消")
                await("Cancel did not finish", timeoutMs = 120_000) { !models.switching }
                check(models.textDevice == GgufDevice.CPU && models.failedModel.isEmpty())
                settle()
                tapModal(target.label)
                await("Second check not started") { models.checkingModel.isNotEmpty() }
                // Switching tabs during the check must not cancel it or trap a touch.
                tapModal("身体追踪")
                await("Tracking tab trapped during check") { find("MediaPipe Full", exact = true) != null }
                await("Second check did not finish", timeoutMs = 120_000) { !models.switching }
                check(models.textDevice == target && models.failedModel.isEmpty())
                tapModal("语音翻译")
                await("Selection row missing") { find(target.label, exact = true) != null }
                settle()
                capture("device-verified", true).recycle()
                checkCompactSwitch(target.label, checked = true)
                checkCompactSwitch("CPU", checked = false)
                closeSheet()
                click(entry, true)
                settle()
                tapModal("语音翻译")
                await("New device absent from overview") { find("文字翻译 · " + target.label, exact = true) != null }
                settle()
                tapModal("文字翻译 · " + target.label)
                await("CPU not available after verification") { button("CPU", true) != null }
                settle()
                tapModal("CPU")
                await("CPU switch missing") { !models.switching && models.textDevice == GgufDevice.CPU }
                check(prefs.getString("textDevice", null) == "CPU")
                closeSheet()
                return
            }
            if (glass) {
                await("Model inventory unavailable", timeoutMs = 90_000) { !activity.tools.components.checking }
                if (landscapeOnly) {
                    checkLandscapeNavigation()
                    page(Page.TRACKING)
                } else for (theme in listOf("light", "dark", "reduced")) {
                    test.runOnMainSync {
                        dark.value = theme == "dark"
                        activity.tools.setAppearance(reduce = theme == "reduced")
                    }
                    settle()
                    checkLibrary(theme)
                }
                test.runOnMainSync {
                    activity.tools.setAppearance(reduce = false)
                    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                await("Model library landscape") { root.width > root.height }
                settle()
                capture("landscape-base").recycle()
                click("模型中心", true)
                await("Missing landscape library") { find("运行库", exact = true) != null }
                settle()
                val tabs = listOf("语音翻译", "身体追踪", "运行库")
                fun hitBoxes() = tabs.map { title -> android.graphics.Rect().also(checkNotNull(button(title, true, includeSelected = true))::getBoundsInScreen) }
                val initial = hitBoxes()
                for (index in listOf(0, 2, 1)) {
                    tapModal(tabs[index])
                    await("Library landscape tab ${tabs[index]}") {
                        button(tabs[index], true, includeSelected = true)?.isSelected == true
                    }
                    SystemClock.sleep(350)
                    check(initial == hitBoxes())
                    capture("landscape-library-$index", true).recycle()
                }
                closeSheet()
                return
            }
            if (motion) {
                test.runOnMainSync { check(activity.setOscTarget(OscTarget())) }
                for (theme in listOf("light", "dark")) {
                    test.runOnMainSync { dark.value = theme == "dark" }
                    page(Page.TEXT)
                    checkMotion(theme)
                }
                return
            }
            if (translationOnly) {
                DatagramSocket(0, InetAddress.getByName(LOCAL_OSC_HOST)).use { socket ->
                    test.runOnMainSync {
                        check(activity.setOscTarget(OscTarget(LOCAL_OSC_HOST, socket.localPort)))
                        activity.chat.edit(activity.chat.input.edit("第二条草稿"))
                    }
                    checkTranslation(socket)
                }
                return
            }
            checkHelp()
            checkManual()
            checkHeader()
            for (theme in listOf("light", "dark")) {
                test.runOnMainSync { dark.value = theme == "dark" }
                page(Page.QUEST)
                if (find("默认模板") != null) click("设备监控", true)
                await("Monitor page not visible") { find("无线 ADB") != null }
                val quest = capture("$theme-quest")
                if (theme == "light") checkPairingSheet()
                click("OSC 目标")
                settle()
                check(find("使用监控设备 IP") != null)
                capture("$theme-target", true).recycle()
                if (theme == "light" && Build.VERSION.SDK_INT >= 30) {
                    click("192.168.100.125")
                    keyboardInsets(modal(), true, "关闭")
                    settle()
                    capture("$theme-keyboard", true).recycle()
                }
                closeSheet()
                val before = windowFrame()
                click(Page.TEXT.title, exact = true)
                // The first frame may be deferred while the IME or dialog is detaching.
                // Sample the app buffer until it moves, without blocking on PNG compression.
                SystemClock.sleep(55)
                val deadline = SystemClock.uptimeMillis() + 850
                var transition = windowFrame()
                while (transition.sameAs(before) && SystemClock.uptimeMillis() < deadline) {
                    transition.recycle()
                    SystemClock.sleep(15)
                    transition = windowFrame()
                }
                File(output, "$theme-transition.png").outputStream().use {
                    check(transition.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                await("Chat tab did not settle") { activity.ui.page == Page.TEXT && editor() != null }
                settle()
                val text = capture("$theme-manual")
                check(!quest.sameAs(text)) { "Tab did not change" }
                if (ValueAnimator.areAnimatorsEnabled()) {
                    check(!transition.sameAs(before) && !transition.sameAs(text)) { "No intermediate frame" }
                }
                quest.recycle(); before.recycle(); transition.recycle(); text.recycle()
                swipeToCaptions()
                page(Page.TRACKING)
                check(find("无线 ADB") == null && !activity.ui.cameraOpen)
                capture("$theme-tracking").recycle()
                if (activity.models.ready(activity.ui.model)) {
                    click(activity.ui.model.label)
                    await("Component sheet") { find("模型中心") != null }
                    settle()
                    capture("$theme-components", true).recycle()
                    click("运行库", true)
                    settle()
                    capture("$theme-runtimes", true).recycle()
                    closeSheet()
                }
                page(Page.SETTINGS)
                click("性能测试")
                settle()
                assertSecure(false)
                capture("$theme-benchmark", true).recycle()
                closeSheet()
                click("模型预热")
                settle()
                capture("$theme-warmup", true).recycle()
                closeSheet()
            }
            val switches = 15
            repeat(switches) { i ->
                test.runOnMainSync { activity.ui.page = Page.entries[i % Page.entries.size] }
                SystemClock.sleep(58)
            }
            settle()
            check(activity.ui.page == Page.entries[(switches - 1) % Page.entries.size] && !activity.ui.cameraOpen)
            check(find("默认模板") == null && find("无线 ADB") == null)
            test.runOnMainSync { narrow.value = true }
            page(Page.QUEST)
            capture("narrow-quest").recycle()
            page(Page.TEXT)
            checkSwitchRow("实时显示", "翻译", "智能拆分")
            capture("narrow-manual").recycle()
            test.runOnMainSync { activity.tools.setAppearance(reduce = true) }
            page(Page.QUEST)
            capture("solid-quest").recycle()
            test.runOnMainSync {
                activity.tools.setAppearance(reduce = false)
                narrow.value = false
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            await("Activity did not rotate") { root.width > root.height }
            settle()
            checkLandscapeNavigation()
            if (Build.VERSION.SDK_INT >= 30) {
                page(Page.TEXT)
                type("横屏输入 · 你好")
                check(editor()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                keyboardInsets(root, true, "发送一次")
                settle()
                capture("landscape-keyboard").recycle()
                await("Landscape send hidden by IME") { button("发送一次")?.isEnabled == true }
            }
            check(!activity.ui.cameraOpen && activity.tools.voice == null && activity.tools.dictation == null)
        } finally {
            test.runOnMainSync { activity.finish() }
            test.waitForIdleSync()
            prefs.edit(commit = true) { clear() }
        }
    }
}

internal val Page.title get() = when (this) {
    Page.TEXT -> "聊天"
    Page.CAPTIONS -> "字幕"
    Page.QUEST -> "监控"
    Page.TRACKING -> "追踪"
    Page.SETTINGS -> "设置"
}
