package com.example.nicotv.ui.login

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout

/**
 * Hosts a [WebView] and (optionally) a D-pad driven virtual mouse cursor on top of it.
 *
 * Cursor mode (default ON): arrow keys move the pointer (accelerating while held; pushing against the top/bottom edge
 * scrolls the page), Center/Enter performs a tap at the pointer via dispatched touch MotionEvents. This is the most
 * robust way to operate SPA login pages and the Cloudflare Turnstile iframe with a D-pad only remote.
 *
 * Normal mode: keys are passed to the WebView untouched (native focus navigation).
 *
 * Toggle: Menu / Info / Guide / Settings / coloured keys, or hold Center (works on every remote).
 */
@SuppressLint("ViewConstructor")
internal class CursorWebFrame(context: Context, val webView: WebView) : FrameLayout(context) {

    var onModeChanged: ((Boolean) -> Unit)? = null

    var cursorMode: Boolean = true
        private set

    private val density = resources.displayMetrics.density
    private val overlay = CursorOverlay(context)
    private var cx = 0f
    private var cy = 0f
    private var centerHeld = false
    private var centerLongHandled = false

    init {
        addView(webView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        overlay.isFocusable = false
        overlay.isClickable = false
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw == 0 && oldh == 0) {
            cx = w / 2f
            cy = h / 2f
        } else {
            cx = cx.coerceIn(0f, (w - 1).coerceAtLeast(0).toFloat())
            cy = cy.coerceIn(0f, (h - 1).coerceAtLeast(0).toFloat())
        }
        overlay.update(cx, cy, cursorMode)
    }

    fun setCursorMode(on: Boolean) {
        if (cursorMode == on) return
        cursorMode = on
        overlay.update(cx, cy, on)
        onModeChanged?.invoke(on)
    }

    fun requestWebFocus() {
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN

        if (code in TOGGLE_KEYS) {
            if (down && event.repeatCount == 0) setCursorMode(!cursorMode)
            return true
        }

        if (code in CENTER_KEYS) return handleCenter(event, down)

        if (down || event.action == KeyEvent.ACTION_UP) {
            when (code) {
                KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    if (down) scrollPage(height * 0.8f)
                    return true
                }
                KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                    if (down) scrollPage(-height * 0.8f)
                    return true
                }
            }
        }

        if (cursorMode && code in DPAD_KEYS) {
            if (down) moveCursor(code, event.repeatCount)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleCenter(event: KeyEvent, down: Boolean): Boolean {
        if (cursorMode) {
            if (down) {
                if (event.repeatCount == 0) {
                    centerHeld = true
                    centerLongHandled = false
                } else if (centerHeld && !centerLongHandled) {
                    centerLongHandled = true
                    setCursorMode(false)
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                if (centerHeld && !centerLongHandled) tapAtCursor()
                centerHeld = false
                centerLongHandled = false
            }
            return true
        }
        // Normal mode: pass through, but a held key switches back to cursor mode.
        if (down && event.repeatCount >= 1) {
            if (!centerLongHandled) {
                centerLongHandled = true
                setCursorMode(true)
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_UP && centerLongHandled) {
            centerLongHandled = false
            return true
        }
        if (down && event.repeatCount == 0) centerLongHandled = false
        return super.dispatchKeyEvent(event)
    }

    private fun moveCursor(code: Int, repeat: Int) {
        val step = (10f + (repeat.coerceAtMost(30)) * 3f) * density
        var dx = 0f
        var dy = 0f
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> dx = -step
            KeyEvent.KEYCODE_DPAD_RIGHT -> dx = step
            KeyEvent.KEYCODE_DPAD_UP -> dy = -step
            KeyEvent.KEYCODE_DPAD_DOWN -> dy = step
        }
        val maxX = (width - 1).coerceAtLeast(0).toFloat()
        val maxY = (height - 1).coerceAtLeast(0).toFloat()
        val nx = (cx + dx).coerceIn(0f, maxX)
        val ny = (cy + dy).coerceIn(0f, maxY)
        // Pushing against the top/bottom edge scrolls the page instead.
        if (dy != 0f && ny == cy) scrollPage(dy)
        cx = nx
        cy = ny
        overlay.update(cx, cy, cursorMode)
    }

    private fun scrollPage(dyPx: Float) {
        val cssPx = (dyPx / density).toInt()
        webView.evaluateJavascript("window.scrollBy(0,$cssPx)", null)
    }

    /** Dispatches a short tap (touch down + up) at the cursor position to the WebView. */
    private fun tapAtCursor() {
        requestWebFocus()
        val downTime = SystemClock.uptimeMillis()
        val x = cx
        val y = cy
        webView.dispatchTouchEvent(touch(downTime, downTime, MotionEvent.ACTION_DOWN, x, y))
        postDelayed({
            val t = SystemClock.uptimeMillis()
            webView.dispatchTouchEvent(touch(downTime, t, MotionEvent.ACTION_UP, x, y))
        }, TAP_DURATION_MS)
    }

    private fun touch(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float): MotionEvent {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            },
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
                size = 1f
            },
        )
        return MotionEvent.obtain(
            downTime, eventTime, action, 1, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
    }

    private inner class CursorOverlay(context: Context) : View(context) {
        private var px = 0f
        private var py = 0f
        private var show = true
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66FF3366
            style = Paint.Style.FILL
        }
        private val path = Path()

        fun update(x: Float, y: Float, visible: Boolean) {
            px = x
            py = y
            show = visible
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (!show) return
            val s = density * 26f
            canvas.drawCircle(px, py, 6f * density, ring)
            path.reset()
            path.moveTo(px, py)
            path.lineTo(px, py + s)
            path.lineTo(px + s * 0.28f, py + s * 0.74f)
            path.lineTo(px + s * 0.48f, py + s * 1.08f)
            path.lineTo(px + s * 0.62f, py + s * 1.0f)
            path.lineTo(px + s * 0.42f, py + s * 0.68f)
            path.lineTo(px + s * 0.78f, py + s * 0.68f)
            path.close()
            canvas.drawPath(path, fill)
            canvas.drawPath(path, stroke)
        }
    }

    private companion object {
        const val TAP_DURATION_MS = 60L

        val TOGGLE_KEYS = setOf(
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_SETTINGS,
            KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_PROG_GREEN, KeyEvent.KEYCODE_PROG_YELLOW,
            KeyEvent.KEYCODE_PROG_BLUE,
        )
        val CENTER_KEYS = setOf(
            // KEYCODE_ENTER is deliberately excluded: the IME's Enter/Done key arrives as ENTER and must reach the page.
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BUTTON_A,
        )
        val DPAD_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
        )
    }
}
