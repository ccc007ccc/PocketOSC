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
import android.os.SystemClock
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
import java.io.File

/** Draw only our app with synthetic preferences. Do not capture the display, keyboard or camera. */
internal object LayoutChecks {
    @JvmStatic fun run(test: Instrumentation, settings: String) {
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
        val output = File(context.cacheDir, "layout").apply { mkdirs() }
        output.listFiles()?.filter { it.extension == "png" }?.forEach { it.delete() }
        val activity = test.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val dark = mutableStateOf(false)
        val narrow = mutableStateOf(false)
        val root = activity.window.decorView
        val automation = test.uiAutomation
        fun await(step: String, ready: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 4000
            while (!ready()) {
                check(SystemClock.uptimeMillis() < deadline) { step }
                SystemClock.sleep(40)
            }
        }
        fun find(label: String, node: AccessibilityNodeInfo? = automation.rootInActiveWindow): AccessibilityNodeInfo? {
            if (node == null || node.packageName != context.packageName) return null
            if (node.isVisibleToUser && (node.text?.startsWith(label) == true || node.contentDescription?.toString() == label)) return node
            for (i in 0 until node.childCount) find(label, node.getChild(i))?.let { return it }
            return null
        }
        fun click(label: String) {
            await("Missing control: $label") { find(label) != null }
            var node = find(label)
            while (node != null && !node.isClickable) node = node.parent
            check(node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Cannot click $label" }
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
        fun swipeBack() {
            val start = SystemClock.uptimeMillis()
            for (i in 0..12) {
                val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 12 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                test.runOnMainSync {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                        root.width * (.12f + i * .062f), root.height * .41f, 0)
                    root.dispatchTouchEvent(event)
                    event.recycle()
                }
                SystemClock.sleep(14)
            }
            await("Swipe did not settle on text") { activity.ui.page == Page.TEXT && find("默认模板") != null }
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
                check(find("默认模板") != null)
                val text = capture("$theme-text")
                check(!quest.sameAs(text)) { "Tab did not change" }
                if (ValueAnimator.areAnimatorsEnabled()) {
                    check(!transition.sameAs(quest) && !transition.sameAs(text)) { "No intermediate frame" }
                }
                quest.recycle(); transition.recycle(); text.recycle()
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
                swipeBack()
            }
            repeat(15) { i ->
                test.runOnMainSync { activity.ui.page = Page.entries[i % Page.entries.size] }
                SystemClock.sleep(58)
            }
            SystemClock.sleep(560)
            check(activity.ui.page == Page.TRACKING && !activity.ui.cameraOpen)
            check(find("默认模板") == null && find("无线 ADB") == null)
            test.runOnMainSync { activity.ui.page = Page.QUEST; narrow.value = true }
            SystemClock.sleep(650)
            capture("narrow-quest").recycle()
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
        } finally {
            test.runOnMainSync { activity.finish() }
            test.waitForIdleSync()
            prefs.edit(commit = true) { clear() }
        }
    }
}
