package io.github.channelramble.multiappaudio.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.TypedValue
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The Material 3 Expressive slider: a thick rounded track split by a slim bar handle, with a gap
 * either side of it, sized and coloured as in Android's own sound pop-up, with an [icon] inside its
 * far end. The handle thins while it's
 * held. Tap anywhere to jump there; drag sideways to slide (a vertical drag is left to the list
 * around it). [detent], when set, is marked on the track and holds the value briefly as you pass
 * it. Under the finger it has a grain as it moves, a notch at the detent and a stop at each end
 * (see [Haptics.Slide]).
 *
 * Reads to TalkBack as a seek bar, with the value from [describe].
 */
class ExpressiveSlider(context: Context, private val palette: Palette) : View(context) {

    interface Listener {
        fun onValueChanged(value: Int, fromUser: Boolean)
        fun onStartTracking() {}
        fun onStopTracking() {}
    }

    var listener: Listener? = null

    var max: Int = 100
        set(v) {
            field = max(1, v)
            if (value > field) update(field)
            invalidate()
        }

    /** The value; changed through [update], so TalkBack hears about it. */
    var value: Int = 0
        private set

    var detent: Int? = null
        set(v) {
            field = v
            invalidate()
        }

    /** Drawn inside the track's far end, given its colour for the part of the track it is on. */
    var icon: Drawable? = null
        set(v) {
            field = v
            invalidate()
        }

    /** A tap on the [icon]; without it, a tap there sets the value like anywhere else. */
    var onIconTap: (() -> Unit)? = null

    /** How much one accessibility or arrow-key step moves the value. */
    var step: Int = 1

    /**
     * The value as read out by TalkBack. Not a share of [max]: with boost on (max 200), 100 must
     * read as 100%, not 50.
     */
    var describe: (Int) -> String = { "$it%" }
        set(v) {
            field = v
            stateDescription = v(value)
        }

    private val trackHeight = dp(40f)
    private val handleWidth = dp(4f)
    private val handleWidthPressed = dp(2f)
    private val handleHeight = dp(52f)
    private val gap = dp(6f)
    private val innerRadius = dp(2f)
    private val dotRadius = dp(2f)
    private val outerRadius = dp(12f)
    private val iconSize = dp(24f)
    private val iconInset = dp(8f)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.primary }
    private val inactivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.surfaceContainerHigh }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.primary }
    private val dotOnInactive = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.primary }
    private val dotOnActive = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.surfaceContainerHigh }
    private val path = Path()
    private val rect = RectF()
    private val radii = FloatArray(8)

    private var currentHandleWidth = handleWidth
    private var handleAnimator: ValueAnimator? = null
    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    /** Made anew when a touch starts: [max] and [detent] can change between touches. */
    private var slide = Haptics.Slide(max, detent)

    init {
        isFocusable = true
        isClickable = true
        minimumHeight = dp(48f).toInt()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        stateDescription = describe(value)
    }

    /** Sets the value from code (no listener call for user changes). */
    fun setValue(v: Int) {
        val next = v.coerceIn(0, max)
        if (next == value) return
        update(next)
        invalidate()
        listener?.onValueChanged(next, false)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = max(minimumHeight, handleHeight.toInt()) + paddingTop + paddingBottom
        setMeasuredDimension(
            getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec),
        )
    }

    private val left get() = paddingLeft + handleWidth / 2
    private val right get() = width - paddingRight - handleWidth / 2
    private val isRtl get() = layoutDirection == LAYOUT_DIRECTION_RTL

    private fun xFor(v: Int): Float = SliderTrack.x(v, max, left, right, isRtl)

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        val top = cy - trackHeight / 2
        val bottom = cy + trackHeight / 2
        val outer = outerRadius
        val x = xFor(value)
        // The track runs from its start edge, the right one right to left (see SliderTrack).
        val rtl = isRtl
        val startX = if (rtl) right else left
        val endX = if (rtl) left else right
        val toEnd = if (rtl) -1f else 1f
        val clear = currentHandleWidth / 2 + gap

        // Active part: rounded at the start, nearly square where it meets the handle's gap.
        val activeEnd = x - toEnd * clear
        val activeLength = (activeEnd - startX) * toEnd
        if (activeLength > 1f) {
            drawSegment(canvas, startX, activeEnd, top, bottom, min(outer, activeLength / 2), min(innerRadius, activeLength / 2), activePaint)
        }
        // Inactive part, up to the far end.
        val inactiveStart = x + toEnd * clear
        val inactiveLength = (endX - inactiveStart) * toEnd
        if (inactiveLength > 1f) {
            drawSegment(canvas, inactiveStart, endX, top, bottom, min(innerRadius, inactiveLength / 2), min(outer, inactiveLength / 2), inactivePaint)
        }
        // The detent mark (100% when boost is on), unless the handle is on it.
        detent?.let { d ->
            if (d in 1 until max && d != value) {
                val dx = xFor(d)
                val paint = if (d < value) dotOnActive else dotOnInactive
                if (abs(dx - x) > gap + currentHandleWidth) canvas.drawCircle(dx, cy, dotRadius, paint)
            }
        }
        icon?.let {
            // At the far end, or before the handle once there is no room left past it.
            val past = inactiveLength >= iconSize + iconInset * 2
            val iconX = (if (past) endX else activeEnd) - toEnd * (iconInset + iconSize / 2)
            it.setTint(if (past) palette.primary else palette.surfaceContainerHigh)
            val half = it.intrinsicWidth.takeIf { w -> w > 0 }?.div(2) ?: (iconSize / 2).toInt()
            it.setBounds(iconX.toInt() - half, cy.toInt() - half, iconX.toInt() + half, cy.toInt() + half)
            it.draw(canvas)
        }
        // Handle.
        rect.set(x - currentHandleWidth / 2, cy - handleHeight / 2, x + currentHandleWidth / 2, cy + handleHeight / 2)
        canvas.drawRoundRect(rect, currentHandleWidth / 2, currentHandleWidth / 2, handlePaint)
    }

    /** A piece of track from [from] to [to], either way round: [fromR] corners at [from], [toR] at [to]. */
    private fun drawSegment(canvas: Canvas, from: Float, to: Float, t: Float, b: Float, fromR: Float, toR: Float, paint: Paint) {
        val leftR = if (from < to) fromR else toR
        val rightR = if (from < to) toR else fromR
        radii[0] = leftR; radii[1] = leftR
        radii[2] = rightR; radii[3] = rightR
        radii[4] = rightR; radii[5] = rightR
        radii[6] = leftR; radii[7] = leftR
        rect.set(min(from, to), t, max(from, to), b)
        path.reset()
        path.addRoundRect(rect, radii, Path.Direction.CW)
        canvas.drawPath(path, paint)
    }

    // ------------------------------------------------------------------------------ input

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragging = false
                slide = Haptics.Slide(max, detent)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) {
                    val dx = abs(event.x - downX)
                    val dy = abs(event.y - downY)
                    if (dx > touchSlop && dx > dy) startDrag()
                    else if (dy > touchSlop) return false // a vertical drag belongs to the list
                }
                if (dragging) setFromX(event.x, tap = false)
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    stopDrag()
                } else if (abs(event.x - downX) <= touchSlop && abs(event.y - downY) <= touchSlop) {
                    if (onIconTap != null && onIcon(event.x)) {
                        onIconTap?.invoke()
                        return true
                    }
                    // A tap jumps there.
                    listener?.onStartTracking()
                    setFromX(event.x, tap = true)
                    listener?.onStopTracking()
                    performClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> if (dragging) stopDrag()
        }
        return true
    }

    private fun onIcon(x: Float) = (if (isRtl) x - left else right - x) <= iconSize + iconInset * 2

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun startDrag() {
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        listener?.onStartTracking()
        animateHandle(handleWidthPressed)
    }

    private fun stopDrag() {
        dragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        animateHandle(handleWidth)
        listener?.onStopTracking()
    }

    private fun setFromX(x: Float, tap: Boolean) {
        var v = SliderTrack.value(x, max, left, right, isRtl)
        val d = detent
        if (d != null && v != d && abs(v - d) <= DETENT_HOLD) v = d
        val feel = if (tap) slide.jumped(value, v) else slide.moved(value, v, SystemClock.uptimeMillis())
        // Before the listener hears of the value: what it does with it mustn't hold the feel up.
        if (feel != null) Haptics.play(this, feel)
        setFromUser(v)
    }

    private fun setFromUser(v: Int) {
        val next = v.coerceIn(0, max)
        if (next == value) return
        update(next)
        invalidate()
        listener?.onValueChanged(next, true)
    }

    private fun update(v: Int) {
        value = v
        // As SeekBar does from Android 11: the view's state description carries the value, and
        // changing it is what tells TalkBack to read the new one.
        stateDescription = describe(v)
    }

    private fun animateHandle(target: Float) {
        handleAnimator?.cancel()
        handleAnimator = ValueAnimator.ofFloat(currentHandleWidth, target).apply {
            duration = 150
            addUpdateListener {
                currentHandleWidth = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val delta = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> SliderTrack.arrowStep(rightArrow = true, step, isRtl)
            KeyEvent.KEYCODE_DPAD_LEFT -> SliderTrack.arrowStep(rightArrow = false, step, isRtl)
            else -> return super.onKeyDown(keyCode, event)
        }
        listener?.onStartTracking()
        setFromUser(value + delta)
        listener?.onStopTracking()
        return true
    }

    // ------------------------------------------------------------------------------ accessibility

    override fun getAccessibilityClassName(): CharSequence = SeekBar::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = SeekBar::class.java.name
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0f, max.toFloat(), value.toFloat(),
        )
        info.stateDescription = describe(value)
        if (isEnabled) {
            if (value > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            if (value < max) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (!isEnabled) return super.performAccessibilityAction(action, arguments)
        val target = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> value + step
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> value - step
            android.R.id.accessibilityActionSetProgress ->
                arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)?.roundToInt()
                    ?: return false
            else -> return super.performAccessibilityAction(action, arguments)
        }
        listener?.onStartTracking()
        setFromUser(target)
        listener?.onStopTracking()
        return true
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private companion object {
        /** How close (in value steps) the slider holds at the detent as you pass it. */
        const val DETENT_HOLD = 4
    }
}
