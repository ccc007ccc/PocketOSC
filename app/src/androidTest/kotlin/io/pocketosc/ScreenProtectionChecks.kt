package io.pocketosc

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.FutureTask

/** Only the check APK. Uses local synthetic touch and mouse events. */
internal object ScreenProtectionChecks {
    @JvmStatic fun run(test: Instrumentation, settings: String) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        val prefs = app.getSharedPreferences(settings, Context.MODE_PRIVATE)
        prefs.edit(commit = true) { clear(); putString("address", ""); putBoolean("oscAutomatic", false) }
        val activity = test.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val root = activity.window.decorView
        val automation = test.uiAutomation
        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()
        fun await(message: String, done: () -> Boolean) {
            val end = SystemClock.uptimeMillis() + 3_000L
            while (!done()) {
                check(SystemClock.uptimeMillis() < end) { message }
                SystemClock.sleep(30)
            }
        }
        fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
            if (node == null || node.packageName != app.packageName) return null
            if (node.isVisibleToUser && node.text?.toString() == label) return node
            for (i in 0 until node.childCount) find(node.getChild(i), label)?.let { return it }
            return null
        }
        fun bars(view: View) = with(requireNotNull(ViewCompat.getRootWindowInsets(view))) {
            listOf(isVisible(WindowInsetsCompat.Type.statusBars()), isVisible(WindowInsetsCompat.Type.navigationBars()))
        }
        fun cover(): View? = WindowInspector.getGlobalWindowViews().lastOrNull { it !== root && it.hasWindowFocus() }
        fun nonBlack(view: View): Int = ui {
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(image))
                val pixels = IntArray(image.width * image.height)
                image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                pixels.count { it != Color.BLACK }
            } finally { image.recycle() }
        }
        fun pointer(view: View, action: Int, down: Long = SystemClock.uptimeMillis(), mouse: Boolean = false) = ui {
            val properties = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = if (mouse) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER
            }
            val coords = MotionEvent.PointerCoords().apply {
                x = view.width * .23f
                y = view.height * .32f
                pressure = 1f
                size = 1f
            }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1,
                arrayOf(properties), arrayOf(coords), 0,
                if (mouse && action == MotionEvent.ACTION_DOWN) MotionEvent.BUTTON_PRIMARY else 0,
                1f, 1f, 0, 0, if (mouse) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { check(view.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        try {
            await("Activity did not take focus") { ui { root.hasWindowFocus() && ViewCompat.getRootWindowInsets(root) != null } }
            val originalBars = ui { bars(root) }
            val originalKeepAwake = ui { root.keepScreenOn }
            ui { activity.ui.page = Page.SETTINGS }
            val label = app.getString(R.string.screen_protection)
            await("Unable to open screen protection") {
                if (ui { cover() != null }) true
                else find(automation.fixtureRoot(activity), label)?.let { node ->
                    generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
                        ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } == true
            }
            await("Black window did not hide status and navigation bars") {
                ui { cover()?.let { ViewCompat.getRootWindowInsets(it) != null && bars(it).none { visible -> visible } } == true }
            }
            val window = ui { checkNotNull(cover()) }
            ui {
                check(window.width >= root.width && window.height >= root.height)
                val params = window.layoutParams as WindowManager.LayoutParams
                check(params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
                check(params.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
            check(nonBlack(window) == 0) { "Idle window is not pure black" }
            val tap = SystemClock.uptimeMillis()
            pointer(window, MotionEvent.ACTION_DOWN, tap)
            pointer(window, MotionEvent.ACTION_UP, tap)
            check(nonBlack(window) > 0) { "Tap did not reveal the lock" }
            await("Lock stayed on screen") { nonBlack(window) == 0 }
            val short = SystemClock.uptimeMillis()
            pointer(window, MotionEvent.ACTION_DOWN, short)
            val initialRing = nonBlack(window)
            SystemClock.sleep(350)
            check(nonBlack(window) >= initialRing)
            pointer(window, MotionEvent.ACTION_CANCEL, short)
            // Starting a fresh hold immediately after cancellation must start the clock over.
            val long = SystemClock.uptimeMillis()
            pointer(window, MotionEvent.ACTION_DOWN, long, mouse = true)
            SystemClock.sleep(550)
            check(ui { cover() === window }) { "Cover unlocked before one second" }
            await("A sustained pointer press did not unlock") { ui { root.hasWindowFocus() && cover() == null } }
            check(SystemClock.uptimeMillis() - long >= 1_000L)
            await("Original status/navigation bar visibility did not return") { ui { bars(root) == originalBars } }
            check(ui { root.keepScreenOn == originalKeepAwake && activity.ui.page == Page.SETTINGS })
        } finally {
            ui { activity.finish() }
            test.waitForIdleSync()
            prefs.edit(commit = true) { clear() }
        }
    }
}
