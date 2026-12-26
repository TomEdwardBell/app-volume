package io.github.channelramble.multiappaudio.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.cos

/** The moving sound bars Android's volume panel shows while something plays. [size] in px. */
class WaveDrawable(private val size: Int, color: Int) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    override fun draw(canvas: Canvas) {
        val unit = bounds.width() / 168f // the size Android's animation is drawn at
        val seconds = SystemClock.uptimeMillis() % LOOP_MS / 1000f
        for (i in TALL.indices) {
            val swing = (1 + cos(2 * PI * (seconds + i * 0.03f)).toFloat()) / 2
            val half = (SHORT[i] + (TALL[i] - SHORT[i]) * swing) / 2 * unit
            val x = bounds.left + (47.25f + i * 18.4f) * unit
            val r = 6 * unit
            val y = bounds.exactCenterY()
            canvas.drawRoundRect(x - r, y - half, x + r, y + half, r, r, paint)
        }
        if (isVisible) invalidateSelf()
    }

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val LOOP_MS = 1_000L
        val TALL = intArrayOf(26, 50, 37, 76, 46)
        val SHORT = intArrayOf(12, 32, 19, 38, 28)
    }
}
