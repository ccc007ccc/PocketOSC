package io.pocketosc.ui.settings

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.pocketosc.R

/** The main activity keeps its existing system bar and keep-awake settings. */
internal class ScreenProtectionDialog(context: Context, exit: () -> Unit) :
    Dialog(context, R.style.ScreenProtectionTheme) {
    private val cover = ScreenProtectionView(this.context, exit)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setCancelable(false)
        setContentView(cover)
        val window = checkNotNull(window)
        window.setBackgroundDrawable(Color.BLACK.toDrawable())
        window.clearFlags(LayoutParams.FLAG_DIM_BEHIND)
        window.addFlags(LayoutParams.FLAG_SECURE or LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setSoftInputMode(LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.setLayout(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        hideSystemBars()
        cover.requestFocus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        val window = checkNotNull(window)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}

internal class ScreenProtectionGesture {
    companion object {
        const val HOLD_MILLIS = 1_000L
        const val HINT_MILLIS = 1_400L
    }
    private var pressedAt: Long? = null
    private var showUntil = 0L

    fun press(time: Long) { pressedAt = time }

    fun progress(time: Long): Float = pressedAt?.let {
        ((time - it) / HOLD_MILLIS.toFloat()).coerceIn(0f, 1f)
    } ?: 0f

    fun visible(time: Long) = pressedAt != null || time < showUntil

    fun reveal(time: Long) { showUntil = time + HINT_MILLIS }

    fun release(time: Long): Boolean {
        val held = progress(time) >= 1f
        pressedAt = null
        return held
    }

    fun reset() {
        pressedAt = null
        showUntil = 0L
    }
}

// Only ScreenProtectionDialog creates this view. It needs an exit callback and is never inflated from XML.
@SuppressLint("ViewConstructor")
private class ScreenProtectionView(context: Context, private val exit: () -> Unit) : View(context) {
    private val gesture = ScreenProtectionGesture()
    private val lock = checkNotNull(context.getDrawable(R.drawable.ic_screen_lock))
    private val density = resources.displayMetrics.density
    private val ring = RectF()
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var holdKey = KeyEvent.KEYCODE_UNKNOWN
    private var complete = false
    private var progress = 0f

    private val unlock = Runnable { if (hasWindowFocus()) exit() }
    private val hideLock = Runnable { invalidate() }
    private val frame = object : Runnable {
        override fun run() {
            progress = gesture.progress(SystemClock.uptimeMillis())
            invalidate()
            if (progress >= 1f) finishHold() else postOnAnimation(this)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = context.getString(R.string.screen_protection_unlock)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        val x = width / 2f
        val y = height / 2f
        val radius = 30f * density
        ring.set(x - radius, y - radius, x + radius, y + radius)
        val half = (14f * density).toInt()
        lock.setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
    }

    override fun onDraw(canvas: Canvas) {
        if (!complete && !gesture.visible(SystemClock.uptimeMillis())) return
        lock.draw(canvas)
        if (pointer != MotionEvent.INVALID_POINTER_ID || holdKey != KeyEvent.KEYCODE_UNKNOWN || complete) {
            ringPaint.color = 0xff3c3c3c.toInt()
            canvas.drawOval(ring, ringPaint)
            ringPaint.color = Color.WHITE
            if (progress > 0f) canvas.drawArc(ring, -90f, progress * 360f, false, ringPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (complete) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (holdKey != KeyEvent.KEYCODE_UNKNOWN ||
                    (event.isFromSource(InputDevice.SOURCE_MOUSE) && !event.isButtonPressed(MotionEvent.BUTTON_PRIMARY))) return true
                pointer = event.getPointerId(0)
                downX = event.x
                downY = event.y
                startHold(event.eventTime)
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (pointer == MotionEvent.INVALID_POINTER_ID) return true
                val index = event.findPointerIndex(pointer)
                if (index < 0 || moved(event.getX(index), event.getY(index))) cancelHold()
                else if (event.actionMasked == MotionEvent.ACTION_UP) {
                    pointer = MotionEvent.INVALID_POINTER_ID
                    if (!releaseHold(event.eventTime)) performClick()
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelHold()
        }
        return true
    }

    private fun moved(x: Float, y: Float): Boolean {
        val dx = x - downX
        val dy = y - downY
        return dx * dx + dy * dy > slop * slop
    }

    private fun isConfirmKey(key: Int) = when (key) {
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_A -> true
        else -> false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isConfirmKey(keyCode)) return super.onKeyDown(keyCode, event)
        if (!complete && event.repeatCount == 0 && holdKey == KeyEvent.KEYCODE_UNKNOWN &&
            pointer == MotionEvent.INVALID_POINTER_ID) {
            holdKey = keyCode
            startHold(event.eventTime)
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!isConfirmKey(keyCode)) return super.onKeyUp(keyCode, event)
        if (!complete && holdKey == keyCode) {
            holdKey = KeyEvent.KEYCODE_UNKNOWN
            if (event.isCanceled) cancelHold() else if (!releaseHold(event.eventTime)) performClick()
        }
        return true
    }

    private fun startHold(time: Long) {
        gesture.press(time)
        progress = 0f
        removeCallbacks(hideLock)
        removeCallbacks(frame)
        postOnAnimation(frame)
        invalidate()
    }

    private fun releaseHold(time: Long): Boolean {
        removeCallbacks(frame)
        return gesture.release(time).also { held -> if (held) finishHold() }
    }

    private fun finishHold() {
        complete = true
        progress = 1f
        invalidate()
        // Give the complete ring one frame before closing the cover.
        postOnAnimation(unlock)
    }

    private fun cancelHold() {
        removeCallbacks(frame)
        removeCallbacks(unlock)
        removeCallbacks(hideLock)
        pointer = MotionEvent.INVALID_POINTER_ID
        holdKey = KeyEvent.KEYCODE_UNKNOWN
        complete = false
        progress = 0f
        gesture.reset()
        invalidate()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) cancelHold()
    }

    override fun onDetachedFromWindow() {
        cancelHold()
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        gesture.reveal(SystemClock.uptimeMillis())
        progress = 0f
        removeCallbacks(hideLock)
        postDelayed(hideLock, ScreenProtectionGesture.HINT_MILLIS)
        invalidate()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isClickable = true
        info.isLongClickable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,
            context.getString(R.string.screen_protection_show_lock)))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK,
            context.getString(R.string.screen_protection_exit)))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_CLICK -> performClick()
        AccessibilityNodeInfo.ACTION_LONG_CLICK -> { exit(); true }
        else -> super.performAccessibilityAction(action, arguments)
    }
}
