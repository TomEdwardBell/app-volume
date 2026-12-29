package io.github.channelramble.multiappaudio

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import io.github.channelramble.multiappaudio.core.ActiveApps
import io.github.channelramble.multiappaudio.core.AppLabels
import io.github.channelramble.multiappaudio.ui.Expressive
import io.github.channelramble.multiappaudio.ui.Haptics
import io.github.channelramble.multiappaudio.ui.Palette
import io.github.channelramble.multiappaudio.ui.VerticalSlider
import kotlin.math.roundToInt

/**
 * What this app adds to Android's volume slider: a button under it, which brings out a bar for each
 * app that's playing.
 *
 * The button and every bar are windows of their own, as only a window can have the frosted glass
 * Android's slider has. Accessibility windows are above that slider's, so it doesn't take touches
 * on them for touches outside it, which close it. [context] must be an accessibility service's, themed.
 */
class AppVolumeBars(private val context: Context) {

    private val windows = context.getSystemService(WindowManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val config = Config.of(context)
    private val labels = AppLabels(context.packageManager)
    private val palette = Palette(context)
    private val main = Handler(Looper.getMainLooper())

    private var slider: Rect? = null
    private lateinit var place: Place

    private var out = false
    private val bars = ArrayList<Pill>()
    private val updates = ArrayList<() -> Unit>()
    private var barApps = emptyList<String>()
    private var touching = false

    private val apps = button(::toggle).apply {
        setImageResource(R.drawable.ic_apps)
        contentDescription = "App volumes"
    }

    private val button = Pill(FrameLayout(context).apply {
        addView(apps, FrameLayout.LayoutParams(dp(BUTTON), dp(BUTTON), Gravity.CENTER))
    }, radius = WIDTH / 2)

    private val poll = object : Runnable {
        override fun run() {
            update()
            main.postDelayed(this, POLL_MS)
        }
    }

    /** Shows the button, or moves everything along, now that Android's slider is at [bounds]. */
    fun showBeside(bounds: Rect) {
        if (bounds == slider) return
        val first = slider == null
        slider = Rect(bounds)
        val screen = windows.maximumWindowMetrics.bounds
        place = Place(bounds.left, bounds.top, bounds.right, bounds.bottom, screen.width(), screen.height(),
            context.resources.displayMetrics.density)
        button.moveTo(place.buttonX, place.buttonY, place.width)
        if (first) {
            update()
            button.show() // first, to move along with the slider
            // The helper keeps the app list current while this is up.
            AudioControlService.panelOpen = true
            AudioControlService.refresh(context)
            AudioControlService.instance?.requestRescan()
            main.postDelayed(poll, POLL_MS)
        } else if (out && !touching) {
            hideBars()
            showBars()
        }
    }

    fun close() {
        main.removeCallbacksAndMessages(null)
        hideBars()
        button.dismiss()
        AudioControlService.panelOpen = false
        AudioControlService.refresh(context)
    }

    // ------------------------------------------------------------------------------ bars

    private fun toggle() {
        if (out) hideBars() else showBars()
        update()
    }

    private fun hideBars() {
        bars.forEach { it.dismiss() }
        bars.clear()
        updates.clear()
        out = false
    }

    private fun showBars() {
        out = true
        val list = playingApps()
        barApps = list.map { it.pkg }
        list.forEach(::addBar)
        updates.forEach { it() }
        bars.forEach { it.show() }
    }

    /** As many as there is room for beside the slider. */
    private fun playingApps(): List<ActiveApps.App> = AudioControlService.instance?.mixerApps.orEmpty().take(place.bars)

    private fun addBar(app: ActiveApps.App) {
        val pkg = app.pkg
        val name = labels.label(pkg)
        val bar = VerticalSlider(context, palette).apply {
            contentDescription = "$name volume"
            max = config.maxPercent
            onChange = { if (config.setLevel(pkg, it)) levelChanged() }
        }
        val icon = button {
            config.toggleMute(pkg)
            levelChanged()
        }.apply {
            setImageDrawable(runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull())
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = null
        }
        val pill = Pill(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(PADDING), 0, 0)
            addView(bar, LinearLayout.LayoutParams(dp(BAR_WIDTH), place.barHeight))
            addView(icon, LinearLayout.LayoutParams(dp(BUTTON), dp(BUTTON)).apply { topMargin = dp(PADDING) })
        }, radius = 20)
        pill.moveTo(place.barX(bars.size), place.barY, place.pillHeight)
        bars += pill
        updates += {
            val level = config.level(pkg)
            if (!bar.dragging) bar.value = level
            bar.isEnabled = AudioControlService.instance?.mixerApps?.find { it.pkg == pkg }?.let { !it.muted && !it.blocked } ?: true
            icon.alpha = if (level == 0) DISABLED_ALPHA else 1f
            icon.contentDescription = if (level == 0) "Unmute $name" else "Mute $name"
        }
    }

    private fun levelChanged() {
        AudioControlService.volumesChanged(context)
        updates.forEach { it() }
    }

    // ------------------------------------------------------------------------------ state

    private fun update() {
        val list = playingApps().map { it.pkg }
        if (out && list != barApps && !touching) {
            hideBars()
            if (list.isNotEmpty()) showBars()
        }
        apps.isEnabled = list.isNotEmpty()
        apps.imageAlpha = if (list.isNotEmpty()) 255 else (255 * DISABLED_ALPHA).toInt()
        select(apps, out)
        updates.forEach { it() }
    }

    /** Round and in the accent colour when selected, a quiet rounded square when not. */
    private fun select(button: ImageButton, selected: Boolean) {
        if (button.tag == selected) return
        button.tag = selected
        button.imageTintList = ColorStateList.valueOf(if (selected) palette.onPrimary else palette.onSurface)
        button.background = Expressive.ripple(
            Expressive.shape(if (selected) palette.slider else palette.surfaceContainerHighest, dp(if (selected) 20 else 13).toFloat()),
            Palette.alpha(if (selected) palette.onPrimary else palette.onSurface, 0.12f),
        )
    }

    private fun button(onClick: () -> Unit) = ImageButton(context).apply {
        scaleType = ImageView.ScaleType.CENTER
        setPadding(0, 0, 0, 0)
        setOnClickListener {
            Haptics.play(it, Haptics.Feel.TAP)
            onClick()
        }
    }

    /** Android's slider closes when left alone for 3 seconds. Asked to show again, it starts over. */
    private val keepSlider = object : Runnable {
        override fun run() {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
            if (touching) main.postDelayed(this, KEEP_MS)
        }
    }

    private fun touched(down: Boolean) {
        touching = down
        main.removeCallbacks(keepSlider)
        keepSlider.run()
    }

    // ------------------------------------------------------------------------------ windows

    /**
     * Android rounds the blur behind a window to its background's outline, but asks before the first drawing has
     * given the background a size. Without one the answer would be no radius, and the blur would keep square corners.
     */
    private class Glass(color: Int, private val radius: Float) : GradientDrawable() {
        init {
            setColor(color)
            cornerRadius = radius
        }

        override fun getOutline(outline: Outline) {
            if (bounds.isEmpty) outline.setRoundRect(0, 0, 1, 1, radius) else super.getOutline(outline)
        }
    }

    /** One rounded piece of glass, as wide as Android's slider. */
    private inner class Pill(content: View, radius: Int) : Dialog(context, R.style.Theme_MultiAppAudio_Mixer) {

        init {
            setContentView(content)
            window?.apply {
                setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
                val blur = windows.isCrossWindowBlurEnabled
                setBackgroundDrawable(Glass(palette.glass(blur), dp(radius).toFloat()))
                if (blur) Expressive.Blur.background(this, dp(34))
                setGravity(Gravity.TOP or Gravity.LEFT)
                attributes = attributes.apply {
                    // Measured from the corner of the screen, like the slider's place.
                    fitInsetsTypes = 0
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    title = "App volume"
                }
            }
        }

        fun moveTo(x: Int, y: Int, height: Int) {
            window?.attributes = window?.attributes?.also {
                it.x = x
                it.y = y
                it.width = place.width
                it.height = height
                it.windowAnimations = when {
                    palette.sliderIsGlass -> if (place.onLeft) R.style.Animation_Side_Left else R.style.Animation_Side
                    else -> if (place.onLeft) R.style.Animation_Side_Old_Left else R.style.Animation_Side_Old
                }
            }
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> touched(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touched(false)
            }
            return super.dispatchTouchEvent(e)
        }
    }

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).roundToInt()

    /** Where everything goes, in pixels, with Android's slider at [left], [top], [right], [bottom]. */
    internal class Place(
        left: Int, private val top: Int, right: Int, private val bottom: Int,
        private val screenWidth: Int, private val screenHeight: Int, private val density: Float,
    ) {
        private fun px(dp: Int) = (dp * density).roundToInt()

        private val gap = px(GAP)

        /** The slider's own width, unless it has its ringer modes out to the side: it was 56dp before Android 17. */
        val width = (right - left).takeIf { it in px(BAR_WIDTH)..px(WIDTH) + 1 } ?: px(WIDTH)

        /** Where Android has its slider in languages written from right to left. */
        val onLeft = left + right < screenWidth

        /** Bars go towards the middle. */
        private val step = if (onLeft) width + gap else -(width + gap)
        private val column = if (onLeft) left else right - width

        private val below = bottom + gap + width <= screenHeight - gap
        private val above = top - gap - width >= gap

        /** Under the slider; over it, or else next to it, where there is no room. */
        val buttonX = if (below || above) column else column + step
        val buttonY = if (below) bottom + gap else if (above) top - gap - width else bottom - width

        /** As tall as the slider's own bar. */
        val barHeight = (bottom - top - px(SLIDER_REST)).coerceIn(px(MIN_BAR_HEIGHT), px(BAR_HEIGHT))
        val pillHeight = barHeight + px(BUTTON + 3 * PADDING)
        val barY = (bottom - pillHeight).coerceIn(gap, maxOf(gap, screenHeight - gap - pillHeight))

        fun barX(index: Int) = buttonX + (index + 1) * step

        /** How many bars there is room for. */
        val bars = generateSequence(0) { it + 1 }.takeWhile { barX(it) >= gap && barX(it) + width <= screenWidth - gap }.count()
    }

    private companion object {
        const val POLL_MS = 500L
        const val KEEP_MS = 1_500L
        const val DISABLED_ALPHA = 0.38f

        // In dp, measured from Android 17's slider on a Pixel 10 Pro XL.
        const val WIDTH = 60
        const val GAP = 8
        const val BUTTON = 40
        const val PADDING = 10
        const val BAR_WIDTH = 52
        const val BAR_HEIGHT = 250
        const val MIN_BAR_HEIGHT = 96

        /** Android's slider without its bar: the ringer and settings buttons. */
        const val SLIDER_REST = 114
    }
}
