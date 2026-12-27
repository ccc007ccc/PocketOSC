package io.pocketosc

import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import io.pocketosc.ui.ToolboxContent

/** Synthetic window and mouse input on Android. Real Horizon OS and hand tracking are separate checks. */
internal object QuestWindowChecks {
    @JvmStatic fun run(test: Instrumentation, settings: String) {
        val context = test.targetContext
        check(context.packageName == "io.pocketosc.check")
        @Suppress("DEPRECATION")
        val activityInfo = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        check(activityInfo.screenOrientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
            "PocketOSC overrides the Android orientation setting"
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
            return walk(automation.rootInActiveWindow)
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
            test.runOnMainSync {
                check(activity.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                    "PocketOSC requests an orientation during startup"
                }
                activity.questWindow = true
                check(!activity.trackingCameraAvailable())
                // Fit a reduced 2D panel without changing the device's orientation lock or display settings.
                activity.setContent { Box(Modifier.widthIn(max = 480.dp).heightIn(max = 440.dp)) { ToolboxContent(activity) } }
            }
            await("PocketOSC did not start in the text tool") { activity.ui.page == Page.TEXT && find("发送一次") != null }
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
            check(!activity.monitor.running && !activity.tools.micProbe.running && activity.tools.voice == null)
        } finally {
            test.runOnMainSync { activity.finish() }
            test.waitForIdleSync()
            prefs.edit(commit = true) { clear() }
        }
    }
}
