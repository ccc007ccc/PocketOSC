package io.pocketosc

import android.app.Activity
import android.app.ActivityOptions
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** A private, unmirrored display for synthetic app UI. Does not wake or unlock the phone. */
internal class FixtureDisplay(instrumentation: Instrumentation, landscape: Boolean, shallow: Boolean, narrow: Boolean) : AutoCloseable {
    private val context = instrumentation.targetContext
    init { check(context.packageName == "io.pocketosc.check" && Build.VERSION.SDK_INT >= 34) }
    private val sink = ImageReader.newInstance(
        if (narrow) 840 else if (landscape && !shallow) 2340 else 1080,
        if (shallow) 500 else if (landscape) 1080 else 2340,
        PixelFormat.RGBA_8888, 3)
    // CTS-style, short-lived trusted test display. No screen mirroring, system UI or physical input.
    private val display = instrumentation.uiAutomation.run {
        adoptShellPermissionIdentity("android.permission.ADD_TRUSTED_DISPLAY",
            "android.permission.ADD_ALWAYS_UNLOCKED_DISPLAY")
        try {
            val trusted = 1 shl 10 // DisplayManager.VIRTUAL_DISPLAY_FLAG_TRUSTED
            // Separate display group for the app's synthetic test surface only. It has no
            // lock screen of its own. The device and its physical display stay locked.
            val testGroup = (1 shl 11) or (1 shl 12) or (1 shl 13)
            val ownFocus = (1 shl 14) or (1 shl 16) // own focus, never steal top focus
            val rotate = 1 shl 7
            val destroyContentOnRemoval = 1 shl 8
            checkNotNull(context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                "PocketOSC test", sink.width, sink.height, 420, sink.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or trusted or testGroup or ownFocus or rotate or destroyContentOnRemoval,
            ))
        } finally { dropShellPermissionIdentity() }
    }

    init {
        sink.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
    }

    fun launch(test: Instrumentation, intent: Intent): Activity {
        val id = display.display.displayId
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(id)
        val activity = test.startActivitySync(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK), options.toBundle())
        check(activity.display?.displayId == id) { "Did not start on the private test display" }
        return activity
    }

    override fun close() {
        sink.setOnImageAvailableListener(null, null)
        display.release()
        sink.close()
    }
}

internal fun UiAutomation.fixtureRoot(activity: Activity): AccessibilityNodeInfo? {
    val id = if (Build.VERSION.SDK_INT >= 30) activity.display?.displayId else null
    if (id != null && id != 0 && Build.VERSION.SDK_INT >= 34) {
        val task = FutureTask {
            val view = WindowInspector.getGlobalWindowViews().lastOrNull {
                it.display?.displayId == id && it.isShown && it.hasWindowFocus()
            }
            view?.createAccessibilityNodeInfo()?.apply { setQueryFromAppProcessEnabled(view, true) }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) task.run() else activity.runOnUiThread(task)
        return task.get(4, TimeUnit.SECONDS)
    }
    return rootInActiveWindow?.takeIf { it.packageName == activity.packageName }
}
