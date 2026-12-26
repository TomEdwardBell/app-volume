package io.github.channelramble.multiappaudio

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.channelramble.multiappaudio.core.ActiveApps
import io.github.channelramble.multiappaudio.core.AppLabels
import io.github.channelramble.multiappaudio.core.AudioDump
import io.github.channelramble.multiappaudio.ui.Expressive
import io.github.channelramble.multiappaudio.ui.Expressive.style
import io.github.channelramble.multiappaudio.ui.ExpressiveSlider
import io.github.channelramble.multiappaudio.ui.Haptics
import io.github.channelramble.multiappaudio.ui.Palette

/**
 * The App volume panel: a sheet over whatever app is open, made to look like Android's own sound
 * pop-up, with a slider for each app that's playing (tap the icon in it to mute the app). It rises
 * from the bottom of the screen, or drops down from the top (Settings > App volume panel), over a
 * darkened, unblurred app. Changes apply while you drag. Swipe it away, tap outside it, press Done
 * or go back to close it.
 *
 * The panel fills a transparent [window] it is given and draws everything itself, so it can live
 * in a screen of its own ([MixerActivity]: from the notification and the main screen) or in a
 * dialog ([MixerDialog]: from the Quick Settings tile). Whoever hosts it sets [view] as the
 * window's content, calls [attached] once, passes on [resume] and [pause], and
 * sends Back to [close].
 */
class MixerPanel(private val context: Context, private val window: Window, private val host: Host) {

    /** What the panel asks of the screen or dialog it lives in. */
    interface Host {
        /** Takes the panel off screen for good; its closing animation has already run. */
        fun dismiss()
    }

    private class Row(
        val item: LinearLayout,
        val state: TextView,
        val slider: ExpressiveSlider,
    ) {
        /** Whether the level controls take input; not while Android mutes the app. */
        var enabled = true
    }

    private val config by lazy { Config.of(context) }
    private val labels by lazy { AppLabels(context.packageManager) }
    private val palette by lazy { Palette(context) }
    private val main = Handler(Looper.getMainLooper())
    private val rows = HashMap<String, Row>()
    private var shown: List<String>? = null
    private var dragging = 0
    private var closing = false
    private val atTop by lazy { config.panelAtTop }

    private lateinit var scrim: View
    private lateinit var sheet: LinearLayout
    private lateinit var rowList: LinearLayout
    private lateinit var emptyText: TextView

    private val poll = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, POLL_MS)
        }
    }

    /** The panel's content, to set as the window's. */
    val view: View by lazy { buildUi() }

    /** Once, after [view] has become the window's content: the bars and the way in. */
    fun attached() {
        // The bar the sheet sits under takes the sheet's contrast; the other sits on the scrim.
        // The decor view's controller, after the content is set: the window's own throws (it
        // doesn't return null) until the window has a decor view, and the crash would take the
        // helper's process with it. Not on screen yet, the decor view applies it once it is.
        val light = !palette.dark
        window.decorView.windowInsetsController?.setSystemBarsAppearance(
            (if (light && atTop) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0) or
                (if (light && !atTop) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0),
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
        )
        animateIn()
    }

    fun resume() {
        // The helper keeps the app list current; make sure it runs while the panel is open.
        AudioControlService.panelOpen = true
        AudioControlService.refresh(context)
        AudioControlService.instance?.requestRescan()
        main.post(poll)
    }

    fun pause() {
        main.removeCallbacks(poll)
        AudioControlService.panelOpen = false
        AudioControlService.refresh(context)
    }

    // ------------------------------------------------------------------------------ layout

    private fun buildUi(): View {
        val root = FrameLayout(context)
        scrim = View(context).apply {
            alpha = 0f
            setBackgroundColor(SCRIM)
            setOnClickListener { close() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val r = dp(SHEET_RADIUS_DP).toFloat()
        val sheetBackground = Expressive.shape(
            palette.surfaceBright,
            radii = if (atTop) Expressive.corners(0f, 0f, r, r) else Expressive.corners(r, r, 0f, 0f),
        )
        sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true // taps on the sheet must not reach the scrim
            background = sheetBackground
            accessibilityPaneTitle = context.getString(R.string.mixer_title)
        }
        val wide = context.resources.configuration.screenWidthDp >= WIDE_SCREEN_DP
        root.addView(
            sheet,
            FrameLayout.LayoutParams(
                if (wide) dp(SHEET_MAX_WIDTH_DP) else ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (if (atTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL,
            )
        )
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val side = dp(SHEET_PADDING_DP)
            sheet.setPadding(
                side + bars.left,
                dp(24) + if (atTop) bars.top else 0,
                side + bars.right,
                dp(24) + if (atTop) 0 else bars.bottom,
            )
            insets
        }

        val header = TextView(context).apply {
            text = context.getString(R.string.mixer_title)
            style(Expressive.Type.TITLE_LARGE, palette.onSurface)
            setPadding(0, 0, 0, dp(12))
        }
        header.setOnTouchListener(SheetDrag())

        rowList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val maxListHeight = (context.resources.displayMetrics.heightPixels * LIST_MAX_SCREEN_FRACTION).toInt()
        val list = MaxHeightScrollView(context, maxListHeight).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(rowList)
        }
        emptyText = TextView(context).apply {
            text = if (AudioDump.hasPermission(context)) "Nothing playing" else "Open ${context.getString(R.string.app_name)} to finish setup"
            style(Expressive.Type.BODY, palette.onSurfaceVariant)
            setPadding(0, dp(8), 0, dp(8))
            visibility = View.GONE
        }
        val done = Button(context).apply {
            text = "Done"
            style(Expressive.Type.LABEL, palette.surfaceContainerHigh)
            isAllCaps = false
            stateListAnimator = null
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(16), 0, dp(16), 0)
            background = Expressive.ripple(Expressive.shape(palette.primary, dp(20).toFloat()),
                Palette.alpha(palette.surfaceContainerHigh, 0.12f))
            setOnClickListener {
                Haptics.play(it, Haptics.Feel.TAP)
                close()
            }
        }
        sheet.addView(header)
        sheet.addView(list)
        sheet.addView(emptyText)
        sheet.addView(done, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
            gravity = Gravity.END
            topMargin = dp(20)
        })
        return root
    }

    private fun buildRow(app: ActiveApps.App): Row {
        val pkg = app.pkg
        val name = labels.label(pkg)
        val item = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        item.addView(TextView(context).apply {
            text = name
            style(Expressive.Type.BODY_LARGE, palette.onSurface)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO // the slider says it
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(35)))
        val state = TextView(context).apply {
            style(Expressive.Type.BODY_SMALL, palette.onSurface)
            isSingleLine = true
        }
        val slider = ExpressiveSlider(context, palette).apply {
            max = config.maxPercent
            detent = if (max > 100) 100 else null
            step = config.volumeStep
            contentDescription = "$name volume"
            // TalkBack reads what the label shows: "Muted" at 0, and 100% as 100% with boost on.
            describe = { MixerNotification.percentText(it) }
            icon = appIcon(pkg)
            onIconTap = {
                config.toggleMute(pkg)
                Haptics.play(this, if (config.level(pkg) == 0) Haptics.Feel.OFF else Haptics.Feel.ON)
                levelChanged(pkg)
            }
        }
        item.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(SLIDER_DP)))
        item.addView(state)

        val row = Row(item, state, slider)
        showState(row, app)
        row.slider.setValue(config.level(pkg))
        showEnabled(row, !app.muted)
        slider.listener = object : ExpressiveSlider.Listener {
            override fun onValueChanged(value: Int, fromUser: Boolean) {
                if (fromUser && config.setLevel(pkg, value)) levelChanged(pkg)
            }

            override fun onStartTracking() {
                dragging++
            }

            override fun onStopTracking() {
                dragging--
            }
        }
        rows[pkg] = row
        return row
    }

    /**
     * The app's one-colour icon, which the slider tints like Android's own, or its normal one. Its
     * intrinsic size is what makes the drawing in it about 24dp wide.
     */
    private fun appIcon(pkg: String): Drawable? {
        val icon = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull() ?: return null
        val mono = if (Build.VERSION.SDK_INT >= 33) (icon as? AdaptiveIconDrawable)?.monochrome else null
        val size = dp(if (mono != null) MONO_ICON_DP else 24)
        return object : DrawableWrapper(mono?.mutate() ?: icon.mutate()) {
            override fun getIntrinsicWidth() = size
            override fun getIntrinsicHeight() = size
            override fun setTintList(tint: ColorStateList?) {
                if (mono != null) super.setTintList(tint) // a tinted full icon is a plain blob
            }
        }
    }

    // ------------------------------------------------------------------------------ state

    private fun render() {
        val service = AudioControlService.instance
        val apps = service?.mixerApps
        if (apps == null) return
        val keys = apps.map { it.pkg }
        if (keys != shown && dragging == 0) {
            shown = keys
            rows.clear()
            rowList.removeAllViews()
            apps.forEach { rowList.addView(buildRow(it).item) }
        } else {
            for (app in apps) {
                val row = rows[app.pkg] ?: continue
                showState(row, app)
                if (dragging == 0) {
                    // Levels can change outside the panel too (the notification's - / +).
                    row.slider.setValue(config.level(app.pkg))
                    // Not while a control is held: one turned off under the finger never hears
                    // it let go, and would keep the rows from updating.
                    showEnabled(row, !app.muted)
                }
            }
        }
        emptyText.visibility = if (apps.isEmpty()) View.VISIBLE else View.GONE
    }

    /** After a control saved a new level for [pkg]: apply it, and show what's in effect now. */
    private fun levelChanged(pkg: String) {
        AudioControlService.volumesChanged(context)
        rows[pkg]?.let { it.slider.setValue(config.level(pkg)) }
    }

    /** Android mutes the app, so its level can't be heard: its controls are greyed out and off. */
    private fun showEnabled(row: Row, enabled: Boolean) {
        if (row.enabled == enabled) return
        row.enabled = enabled
        row.slider.isEnabled = enabled
        row.slider.alpha = if (enabled) 1f else DISABLED_ALPHA
    }

    private fun showState(row: Row, app: ActiveApps.App) {
        val label = when {
            app.muted -> "Muted by Android"
            app.blocked -> "Can't adjust"
            else -> null
        }
        row.state.visibility = if (label == null) View.GONE else View.VISIBLE
        row.state.text = label
    }

    // ------------------------------------------------------------------------------ actions

    /** Where the sheet sits off screen: above it (top panel) or below it (bottom panel). */
    private fun offscreen(): Float = if (atTop) -sheet.height.toFloat() else sheet.height.toFloat()

    private fun animateIn() {
        sheet.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                sheet.viewTreeObserver.removeOnPreDrawListener(this)
                sheet.translationY = offscreen()
                sheet.animate().translationY(0f).setDuration(ANIM_IN_MS)
                    .setInterpolator(Expressive.Spring(dampingRatio = 0.82f, stiffness = 420f, durationMs = ANIM_IN_MS))
                    .start()
                scrim.animate().alpha(1f).setDuration(SCRIM_MS).start()
                return true
            }
        })
    }

    /** Slides the sheet away, then asks the host to take the panel down. Back, the scrim and a swipe end here. */
    fun close() {
        if (closing) return
        closing = true
        scrim.animate().alpha(0f).setDuration(ANIM_OUT_MS).start()
        sheet.animate().translationY(offscreen()).setDuration(ANIM_OUT_MS)
            .setInterpolator(EMPHASIZED_ACCELERATE).withEndAction { host.dismiss() }.start()
    }

    /**
     * Drag the sheet's heading towards its edge to close it, or let go to settle back.
     * The finger feels the point past which letting go closes it, both ways.
     */
    private inner class SheetDrag : View.OnTouchListener {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var startY = 0f
        private var tracking = false
        private var past = false
        private var velocity: VelocityTracker? = null

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            if (closing) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = e.rawY
                    tracking = false
                    past = false
                    velocity?.recycle()
                    velocity = VelocityTracker.obtain().also { it.addMovement(e) }
                }
                MotionEvent.ACTION_MOVE -> {
                    velocity?.addMovement(e)
                    val toward = towardEdge(e.rawY - startY)
                    if (!tracking && toward > slop) tracking = true
                    if (tracking) {
                        // Towards the edge it follows the finger; the other way it resists.
                        val offset = if (toward >= 0) toward else toward * 0.15f
                        sheet.translationY = if (atTop) -offset else offset
                        scrim.alpha = (1f - toward.coerceAtLeast(0f) / sheet.height * 0.8f).coerceIn(0f, 1f)
                        val nowPast = toward > sheet.height * DISMISS_FRACTION
                        if (nowPast != past) {
                            past = nowPast
                            Haptics.play(sheet, if (nowPast) Haptics.Feel.PAST else Haptics.Feel.BACK)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocity?.addMovement(e)
                    velocity?.computeCurrentVelocity(1000)
                    val fling = towardEdge(velocity?.yVelocity ?: 0f)
                    velocity?.recycle()
                    velocity = null
                    val toward = towardEdge(e.rawY - startY)
                    if (tracking && (toward > sheet.height * DISMISS_FRACTION || fling > dp(FLING_DP_PER_S))) {
                        // Past the point, the finger has felt it already.
                        if (!past) Haptics.play(sheet, Haptics.Feel.FLUNG)
                        close()
                    } else if (tracking) {
                        sheet.animate().translationY(0f).setDuration(SETTLE_MS)
                            .setInterpolator(Expressive.Spring(dampingRatio = 0.7f, stiffness = 600f, durationMs = SETTLE_MS)).start()
                        scrim.animate().alpha(1f).setDuration(SETTLE_MS).start()
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                    }
                    tracking = false
                }
            }
            return true
        }

        /** Distance or speed towards the sheet's own edge (up for the top panel). */
        private fun towardEdge(dy: Float) = if (atTop) -dy else dy
    }

    // ------------------------------------------------------------------------------ helpers

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    /** Wraps its content up to [maxHeight], then scrolls. */
    private class MaxHeightScrollView(context: Context, private val maxHeight: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST))
        }
    }

    companion object {
        private const val POLL_MS = 1_000L
        private const val ANIM_IN_MS = 520L
        private const val ANIM_OUT_MS = 200L
        private const val SCRIM_MS = 240L
        private const val SETTLE_MS = 380L

        /** What Android darkens the screen by behind its own pop-up. */
        private const val SCRIM = 0x99000000.toInt()
        private const val SHEET_RADIUS_DP = 32
        private const val WIDE_SCREEN_DP = 600
        private const val SHEET_MAX_WIDTH_DP = 560
        private const val SHEET_PADDING_DP = 24
        private const val LIST_MAX_SCREEN_FRACTION = 0.6f
        private const val DISMISS_FRACTION = 0.25f
        private const val FLING_DP_PER_S = 900

        private const val SLIDER_DP = 52

        /** An adaptive icon's layers have wide margins: the drawing is under half of them. */
        private const val MONO_ICON_DP = 54

        /** Material's opacity for disabled content. */
        private const val DISABLED_ALPHA = 0.38f
        private val EMPHASIZED_ACCELERATE = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
    }
}
