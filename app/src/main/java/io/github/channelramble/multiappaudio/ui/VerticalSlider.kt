package io.github.channelramble.multiappaudio.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import kotlin.math.roundToInt

/** Material 3's thick upright slider, as in Android's volume panel. */
class VerticalSlider(context: Context, private val palette: Palette) : View(context) {

    /** The user moved it. */
    var onChange: (Int) -> Unit = {}

    var max = 100
        set(v) {
            field = v
            feel = Haptics.Slide(v, null)
        }

    var value = 0
        set(v) {
            val next = v.coerceIn(0, max)
            if (next == field) return
            field = next
            stateDescription = "${next * 100 / max}%"
            invalidate()
        }

    var dragging = false
        private set

    private var feel = Haptics.Slide(max, null)
    private val barColor = palette.slider
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    init {
        isFocusable = true
        stateDescription = "0%"
    }

    /** Where the handle can be: half its room from either end. */
    private val inset get() = dp(2f)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val y = h - inset - (h - 2 * inset) * value / max
        val side = dp(6f)
        val gap = dp(8f)
        segment(canvas, side, 0f, w - side, y - gap, dp(12f), dp(2f), palette.surfaceContainerHighest)
        segment(canvas, side, y + gap, w - side, h, dp(2f), dp(12f), barColor)
        paint.color = barColor
        canvas.drawRoundRect(0f, y - dp(2f), w, y + dp(2f), dp(2f), dp(2f), paint)
    }

    private fun segment(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, topR: Float, bottomR: Float, color: Int) {
        if (b <= t) return
        val limit = (b - t) / 2
        val tr = topR.coerceAtMost(limit)
        val br = bottomR.coerceAtMost(limit)
        path.rewind()
        path.addRoundRect(l, t, r, b, floatArrayOf(tr, tr, tr, tr, br, br, br, br), Path.Direction.CW)
        paint.color = color
        canvas.drawPath(path, paint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                moveTo(e.y)
            }
            MotionEvent.ACTION_MOVE -> moveTo(e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    private fun moveTo(y: Float) =
        set((max * (height - inset - y) / (height - 2 * inset)).roundToInt().coerceIn(0, max))

    private fun set(next: Int) {
        val before = value
        if (next == before) return
        value = next
        feel.moved(before, value, SystemClock.uptimeMillis())?.let { Haptics.play(this, it) }
        onChange(value)
    }

    override fun getAccessibilityClassName(): CharSequence = SeekBar::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val step = (max / 20).coerceAtLeast(1)
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> set((value + step).coerceAtMost(max))
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> set((value - step).coerceAtLeast(0))
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.38f
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
