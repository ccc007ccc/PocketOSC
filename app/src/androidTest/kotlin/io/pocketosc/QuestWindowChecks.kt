package io.pocketosc

import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import io.pocketosc.ui.AlertContent
import io.pocketosc.ui.LocalDevice
import io.pocketosc.ui.NetworkAccess
import io.pocketosc.ui.ToolboxContent
import io.pocketosc.ui.ToolboxTheme
import io.pocketosc.ui.chat.ChatPage
import java.util.concurrent.atomic.AtomicBoolean

/** Private window with synthetic mouse input on Android or Horizon OS. No hand tracking. */
internal object QuestWindowChecks {
    private fun checkSettingsIntents(context: Context) {
        val selected = mutableListOf<String>()
        check(AppSettings.open(context, DeviceProfile.QUEST, notifications = true) { intent ->
            check(intent.`package` == "com.android.settings")
            selected.add(checkNotNull(intent.action))
            when (intent.action) {
                Settings.ACTION_APP_NOTIFICATION_SETTINGS -> {
                    check(intent.getStringExtra(Settings.EXTRA_APP_PACKAGE) == context.packageName)
                    throw ActivityNotFoundException()
                }
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS -> {
                    check(intent.dataString == "package:" + context.packageName)
                    throw SecurityException()
                }
                Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS -> check(intent.data == null)
                else -> error("Unexpected settings route")
            }
        })
        check(selected == AppSettings.destinations(DeviceProfile.QUEST, true))
        check(AppSettings.open(context, DeviceProfile.QUEST, packageName = "org.example.voice") {
            check(it.`package` == "com.android.settings")
            check(it.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS && it.dataString == "package:org.example.voice")
        })
        check(!AppSettings.open(context, DeviceProfile.QUEST) { throw ActivityNotFoundException() })
        check(AppSettings.open(context, DeviceProfile.PICO) {
            check(it.`package` == null)
            if (it.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) throw ActivityNotFoundException()
            check(it.action == Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
        })
        check(AppSettings.open(context, DeviceProfile.STANDARD) {
            check(it.`package` == null && it.dataString == "package:" + context.packageName)
        })
    }

    @JvmStatic fun run(test: Instrumentation, settings: String, pico: Boolean) {
        val context = test.targetContext
        check(context.packageName == "io.pocketosc.check")
        checkSettingsIntents(context)
        @Suppress("DEPRECATION")
        val activityInfo = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        check(activityInfo.screenOrientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
            "PocketOSC overrides the Android orientation setting"
        }
        val panel = checkNotNull(activityInfo.windowLayout) { "Missing initial 2D panel dimensions" }
        check(panel.width > panel.height && panel.height > 0 && kotlin.math.abs(panel.width * 5 - panel.height * 8) <= 8) {
            "Expected a 16:10 initial window, got ${panel.width} x ${panel.height}"
        }
        val prefs = context.getSharedPreferences(settings, Context.MODE_PRIVATE)
        prefs.edit(commit = true) { clear(); putString("address", ""); putBoolean("oscAutomatic", false) }
        val activity = test.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val root = activity.window.decorView
        val automation = test.uiAutomation
        fun find(label: String): AccessibilityNodeInfo? {
            if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
            fun walk(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (node == null || node.packageName != context.packageName) return null
                if (node.isVisibleToUser && (node.text?.toString() == label ||
                        node.contentDescription?.toString() == label)) return node
                for (i in 0 until node.childCount) walk(node.getChild(i))?.let { return it }
                return null
            }
            return walk(automation.fixtureRoot(activity))
        }
        fun await(description: String, ready: () -> Boolean) {
            val until = SystemClock.uptimeMillis() + 5_000
            while (!ready()) {
                check(SystemClock.uptimeMillis() < until) { "$description (page=${activity.ui.page})" }
                SystemClock.sleep(40)
            }
        }
        fun mouseChoose(label: String) {
            var node: AccessibilityNodeInfo? = null
            await("Missing pointer target $label") { node = find(label); node != null }
            val rect = Rect().also { checkNotNull(node).getBoundsInScreen(it) }
            test.runOnMainSync {
                val origin = IntArray(2).also(root::getLocationOnScreen)
                val position = MotionEvent.PointerCoords().apply {
                    x = (rect.centerX() - origin[0]).toFloat()
                    y = (rect.centerY() - origin[1]).toFloat()
                    pressure = 1f
                    size = 1f
                }
                val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
                val down = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val buttons = if (action == MotionEvent.ACTION_DOWN) MotionEvent.BUTTON_PRIMARY else 0
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1,
                        arrayOf(pointer), arrayOf(position), 0, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
                    try {
                        if (action == MotionEvent.ACTION_HOVER_MOVE) root.dispatchGenericMotionEvent(event)
                        else root.dispatchTouchEvent(event)
                    } finally { event.recycle() }
                }
            }
        }
        try {
            val initialTitle = when (activity.deviceProfile) {
                DeviceProfile.QUEST -> R.string.bg_quest_title
                DeviceProfile.PICO -> R.string.bg_pico_title
                else -> R.string.bg_first_title
            }
            await("Missing one-time background guidance") { find(activity.getString(initialTitle)) != null }
            test.runOnMainSync {
                check(activity.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                    "PocketOSC requests an orientation during startup"
                }
                activity.deviceProfile = if (pico) DeviceProfile.PICO else DeviceProfile.QUEST
                check(!activity.trackingCameraAvailable())
                // Fit a reduced 2D panel without changing the device's orientation lock or display settings.
                activity.setContent { Box(Modifier.widthIn(max = 480.dp).heightIn(max = 440.dp)) { ToolboxContent(activity) } }
            }
            await("PocketOSC did not open the text tool") { activity.ui.page == Page.TEXT }
            val title = activity.getString(if (pico) R.string.bg_pico_title else R.string.bg_quest_title)
            await("Missing one-time headset background guidance") { find(title) != null }
            await("Could not dismiss background guidance") {
                generateSequence(find("稍后")) { it.parent }.firstOrNull { it.isClickable }
                    ?.let { it.isEnabled && it.performAction(AccessibilityNodeInfo.ACTION_CLICK) } == true
            }
            await("Background guidance did not dismiss") { find(title) == null }
            check(activity.tools.backgroundSettingsPromptSeen) { "Dismissing the first-run guidance was not saved" }
            for (page in listOf(Page.CAPTIONS, Page.QUEST, Page.SETTINGS, Page.TRACKING, Page.TEXT)) {
                SystemClock.sleep(400)
                mouseChoose(page.title)
                await("Pointer did not open ${page.title}") {
                    activity.ui.page == page && find(when (page) {
                        Page.CAPTIONS -> "头顶字幕"
                        Page.TEXT -> "发送一次"
                        Page.QUEST -> "设备监控"
                        Page.SETTINGS -> "屏幕常亮防烧屏"
                        Page.TRACKING -> "使用手机进行身体追踪"
                    }) != null
                }
            }
            SystemClock.sleep(400)
            mouseChoose(Page.TRACKING.title)
            await("Missing phone tracking guidance") { find("使用手机进行身体追踪") != null }
            check(find("打开相机") == null && !activity.ui.cameraOpen)
            // Check the focus semantics in addition to pointer activation.
            val settingsTab = checkNotNull(find(Page.SETTINGS.title))
            val focusTarget = generateSequence(settingsTab) { it.parent }.first { it.isFocusable }
            check(focusTarget.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) { "Settings tab cannot take focus" }
            await("Settings tab did not take focus") {
                find(Page.SETTINGS.title)?.let { generateSequence(it) { node -> node.parent }.any { node -> node.isFocused } } == true
            }
            test.runOnMainSync {
                val now = SystemClock.uptimeMillis()
                root.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
                root.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            }
            await("Focused settings tab could not be activated") { activity.ui.page == Page.SETTINGS && find("屏幕常亮防烧屏") != null }
            check(!activity.monitor.running && activity.tools.voice == null)

            // A shallow window with Split enabled used to measure the switches and summary
            // before the editor. The wrapped row could leave zero height for Send.
            val requested = AtomicBoolean()
            test.runOnMainSync {
                activity.ui.page = Page.TEXT
                check(activity.osc.target.endpoint == null)
                activity.chat.editManual("Quest window", composing = false)
                activity.chat.enableSplit(true)
                activity.setContent {
                    CompositionLocalProvider(LocalDevice provides DeviceProfile.QUEST,
                        LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                        ToolboxTheme(activity) {
                            Box(Modifier.requiredSize(230.dp, 142.dp)) {
                                ChatPage(activity.tools, wide = false, openTarget = { requested.set(true) },
                                    network = NetworkAccess { _, _ -> error("Unexpected network request") })
                            }
                        }
                    }
                }
            }
            val choose = activity.getString(R.string.choose_target)
            await("Composer controls were clipped by the split summary") {
                val item = find(choose) ?: return@await false
                val button = generateSequence(item) { it.parent }.firstOrNull { it.isClickable } ?: return@await false
                val bounds = Rect().also(button::getBoundsInScreen)
                val size = activity.resources.displayMetrics.density * 51
                bounds.width() >= size && bounds.height() >= size && find(activity.getString(R.string.chat_live)) != null
            }
            mouseChoose(choose)
            await("Pointer missed the compact editor action") { requested.get() }

            // Reuse the same content while the available height changes, as when the
            // IME opens. An ordinary dialog pins the buttons. A short one must let
            // the user read the body first and then reach the button by scrolling.
            val shallow = mutableStateOf(false)
            val accepted = AtomicBoolean()
            test.runOnMainSync {
                activity.setContent {
                    CompositionLocalProvider(LocalDevice provides DeviceProfile.QUEST,
                        LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                        ToolboxTheme(activity) {
                            Box(Modifier.requiredSize(268.dp, if (shallow.value) 142.dp else 260.dp)) {
                                AlertContent(confirmButton = {
                                    TextButton(onClick = { accepted.set(true) }) { Text("Confirm") }
                                }, dismissButton = null, title = { Text("Setup\nLicense") }) {
                                    Column {
                                        Text("Terms")
                                        Spacer(Modifier.height(104.dp))
                                        Text("End of terms")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            await("Regular dialog lost its fixed action") { find("Terms") != null && find("Confirm") != null }
            test.runOnMainSync { shallow.value = true }
            await("Reduced dialog clipped its terms") { find("Terms") != null && find("Confirm") == null }
            val terms = checkNotNull(find("Terms"))
            check(generateSequence(terms) { it.parent }.any {
                it.isScrollable && it.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }) { "Reduced dialog cannot scroll to its action" }
            await("Reduced dialog lost its action") { find("End of terms") != null && find("Confirm") != null }
            test.waitForIdleSync()
            mouseChoose("Confirm")
            await("Reduced dialog action was unreachable") { accepted.get() }
            test.runOnMainSync { shallow.value = false }
            await("Expanded dialog did not reset") { find("Terms") != null && find("Confirm") != null }
        } finally {
            test.runOnMainSync { activity.finish() }
            test.waitForIdleSync()
            prefs.edit(commit = true) { clear() }
        }
    }
}
