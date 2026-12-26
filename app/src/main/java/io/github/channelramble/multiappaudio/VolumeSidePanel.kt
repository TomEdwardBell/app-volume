package io.github.channelramble.multiappaudio

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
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
import io.github.channelramble.multiappaudio.ui.WaveDrawable

/**
 * What the volume buttons show: Android's own panel, in its place at the side of the screen, with
 * more bars coming out of it: one for each app that's playing, or one for each other kind of sound
 * (calls, ringtone, notifications, alarms). Android floats extra bars beside its panel the same way.
 *
 * The panel and every extra bar are windows of their own, as only a window can have the frosted
 * glass Android's has. They take no focus and only the touches on themselves, so the app under
 * them carries on, and they go away once left alone. [context] must be an accessibility
 * service's, themed. Sizes are measured from Android 17's on a Pixel 10 Pro XL, and [Fit] makes
 * them fit smaller screens.
 */
class VolumeSidePanel(private val context: Context, private val openSoundSettings: () -> Unit) {

    private enum class Extra { APPS, SOUNDS }

    private class Sound(val stream: Int, val name: String, val icon: Int, val iconOff: Int)

    private val windows = context.getSystemService(WindowManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val config = Config.of(context)
    private val labels = AppLabels(context.packageManager)
    private val palette = Palette(context)
    private val main = Handler(Looper.getMainLooper())
    private val fit = context.resources.configuration.let { Fit(it.screenWidthDp, it.screenHeightDp) }

    /** Which extra bars are out, their windows, and what keeps each one up to date. */
    private var extra: Extra? = null
    private val bars = ArrayList<Pill>()
    private val updates = ArrayList<() -> Unit>()
    private var barApps = emptyList<String>()

    private val slider = VerticalSlider(context, palette).apply {
        contentDescription = "Media volume"
        max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        onChange = { audio.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) }
    }

    private val ringer = button {
        // Android's own panel, for all three modes: silent set by an app turns on Do Not Disturb.
        close()
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
    }

    private val apps = button { toggle(Extra.APPS) }.apply {
        setImageResource(R.drawable.ic_apps)
        contentDescription = "App volumes"
    }

    private val wave = WaveDrawable(dp(37), palette.primary)
    private val still = context.getDrawable(R.drawable.ic_tune)?.mutate()?.apply { setTint(palette.primary) }

    private val sounds = button { toggle(Extra.SOUNDS) }.apply {
        contentDescription = "Other volumes"
        background = Expressive.ripple(null, Palette.alpha(palette.primary, 0.12f), Expressive.shape(-1, dp(20).toFloat()))
        setOnLongClickListener {
            close()
            openSoundSettings()
            true
        }
    }

    private val panel = Pill(LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(8), 0, dp(10))
        addView(ringer, LinearLayout.LayoutParams(dp(BUTTON), dp(BUTTON)))
        addView(slider, LinearLayout.LayoutParams(dp(BAR_WIDTH), dp(fit.barHeight)).apply { topMargin = dp(11); bottomMargin = dp(10) })
        addView(apps, LinearLayout.LayoutParams(dp(BUTTON), dp(BUTTON)))
        addView(sounds, LinearLayout.LayoutParams(dp(BUTTON), dp(BUTTON)).apply { topMargin = dp(8) })
    }, height = fit.panelHeight, radius = 30, right = MARGIN, barTop = PANEL_BAR_TOP)

    private val leftAlone = Runnable { close() }

    private val poll = object : Runnable {
        override fun run() {
            update()
            main.postDelayed(this, POLL_MS)
        }
    }

    val open get() = panel.isShowing

    fun show() {
        // The helper keeps the app list current while this is up.
        AudioControlService.panelOpen = true
        AudioControlService.refresh(context)
        AudioControlService.instance?.requestRescan()
        update()
        panel.show()
        main.postDelayed(poll, POLL_MS)
    }

    /** A volume button changed the phone's volume: show it, and stay up a while longer. */
    fun volumeKeyPressed() {
        update()
        closeLater()
    }

    private fun closeLater() {
        main.removeCallbacks(leftAlone)
        main.postDelayed(leftAlone, LEFT_ALONE_MS)
    }

    fun close() {
        if (!panel.isShowing) return
        main.removeCallbacksAndMessages(null)
        hideExtra()
        panel.dismiss()
        AudioControlService.panelOpen = false
        AudioControlService.refresh(context)
    }

    // ------------------------------------------------------------------------------ extra bars

    private fun toggle(which: Extra) {
        val again = extra == which
        hideExtra()
        if (!again) showExtra(which)
        update()
    }

    private fun hideExtra() {
        bars.forEach { it.dismiss() }
        bars.clear()
        updates.clear()
        extra = null
    }

    private fun showExtra(which: Extra) {
        extra = which
        when (which) {
            Extra.APPS -> {
                val list = playingApps()
                barApps = list.map { it.pkg }
                list.forEach(::addApp)
            }
            // From the panel outwards.
            Extra.SOUNDS -> SOUNDS.take(fit.extraBars).forEach(::addSound)
        }
        updates.forEach { it() }
        bars.forEach { it.show() }
    }

    /** As many as there is room for beside the panel. */
    private fun playingApps(): List<ActiveApps.App> = AudioControlService.instance?.mixerApps.orEmpty().take(fit.extraBars)

    private fun addBar(content: View, height: Int) {
        bars += Pill(content, height, radius = 20, right = MARGIN + (bars.size + 1) * (WIDTH + SPACING), barTop = BAR_PADDING)
    }

    private fun addSound(sound: Sound) {
        val bar = VerticalSlider(context, palette).apply {
            contentDescription = "${sound.name} volume"
            max = audio.getStreamMaxVolume(sound.stream)
            min = audio.getStreamMinVolume(sound.stream)
            // Refused while the phone is silent, which only Android itself may end.
            onChange = { runCatching { audio.setStreamVolume(sound.stream, it, 0) } }
        }
        addBar(FrameLayout(context).apply {
            addView(bar, FrameLayout.LayoutParams(dp(BAR_WIDTH), dp(fit.barHeight), Gravity.CENTER))
        }, fit.barHeight + 2 * BAR_PADDING)
        updates += {
            if (!bar.dragging) bar.value = audio.getStreamVolume(sound.stream)
            val mode = audio.ringerMode
            bar.isEnabled = when (sound.stream) {
                AudioManager.STREAM_RING -> mode != AudioManager.RINGER_MODE_SILENT
                AudioManager.STREAM_NOTIFICATION -> mode == AudioManager.RINGER_MODE_NORMAL
                else -> true
            }
            bar.icon = if (bar.value == 0) sound.iconOff else sound.icon
        }
    }

    private fun addApp(app: ActiveApps.App) {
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
        addBar(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(BAR_PADDING), 0, 0)
            addView(bar, LinearLayout.LayoutParams(dp(BAR_WIDTH), dp(fit.barHeight)))
            addView(icon, LinearLayout.LayoutParams(dp(BUTTON), dp(BUTTON)).apply { topMargin = dp(BAR_PADDING) })
        }, fit.barHeight + BUTTON + 3 * BAR_PADDING)
        updates += {
            val level = config.level(pkg)
            if (!bar.dragging) bar.value = level
            bar.isEnabled = AudioControlService.instance?.mixerApps?.find { it.pkg == pkg }?.let { !it.muted && !it.blocked } ?: true
            icon.alpha = if (level == 0) 0.38f else 1f
            icon.contentDescription = if (level == 0) "Unmute $name" else "Mute $name"
        }
    }

    private fun levelChanged() {
        AudioControlService.volumesChanged(context)
        updates.forEach { it() }
    }

    // ------------------------------------------------------------------------------ state

    private fun update() {
        if (!slider.dragging) slider.value = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val silent = slider.value == 0
        slider.icon = when {
            onBluetooth() -> if (silent) R.drawable.ic_note_bt_off else R.drawable.ic_note_bt
            else -> if (silent) R.drawable.ic_note_off else R.drawable.ic_note
        }

        val mode = audio.ringerMode
        val on = mode == AudioManager.RINGER_MODE_NORMAL
        ringer.setImageResource(
            when (mode) {
                AudioManager.RINGER_MODE_NORMAL -> R.drawable.ic_ring
                AudioManager.RINGER_MODE_VIBRATE -> R.drawable.ic_vibrate
                else -> R.drawable.ic_ring_off
            }
        )
        ringer.contentDescription = if (on) "Ring" else if (mode == AudioManager.RINGER_MODE_VIBRATE) "Vibrate" else "Silent"
        select(ringer, !on)

        val list = playingApps().map { it.pkg }
        if (extra == Extra.APPS && list != barApps && !touching) {
            hideExtra()
            if (list.isNotEmpty()) showExtra(Extra.APPS)
        }
        apps.isEnabled = list.isNotEmpty()
        apps.imageAlpha = if (list.isNotEmpty()) 255 else 97
        select(apps, extra == Extra.APPS)

        val icon = if (audio.isMusicActive) wave else still
        if (sounds.drawable !== icon) sounds.setImageDrawable(icon)
        updates.forEach { it() }
    }

    /** Whether media plays on a Bluetooth device now. */
    private fun onBluetooth(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        return audio.getAudioDevicesForAttributes(media).any { it.type in BLUETOOTH }
    }

    /** Round and in the accent colour when selected, a quiet rounded square when not. */
    private fun select(button: ImageButton, selected: Boolean) {
        if (button.tag == selected) return
        button.tag = selected
        button.imageTintList = ColorStateList.valueOf(if (selected) palette.onPrimary else palette.onSurface)
        button.background = Expressive.ripple(
            Expressive.shape(if (selected) palette.primary else palette.surfaceContainerHighest, dp(if (selected) 20 else 13).toFloat()),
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

    // ------------------------------------------------------------------------------ windows

    private var touching = false

    /**
     * One rounded piece of glass, [right] dp from the side of the screen. [barTop] is where the bar
     * is in it: the bars of all pieces line up.
     */
    private inner class Pill(content: View, height: Int, radius: Int, private val right: Int, barTop: Int) :
        Dialog(context, R.style.Theme_MultiAppAudio_Mixer) {

        init {
            setContentView(content)
            setCanceledOnTouchOutside(false) // seen to in dispatchTouchEvent
            window?.apply {
                setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                setWindowAnimations(R.style.Animation_Side)
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
                val glass = windows.isCrossWindowBlurEnabled
                setBackgroundDrawable(Expressive.shape(
                    if (glass) Palette.alpha(palette.onPrimary, 0.71f) else palette.surfaceBright, dp(radius).toFloat()))
                if (glass) Expressive.Blur.background(this, dp(34))
                setLayout(dp(WIDTH), dp(height))
                setGravity(Gravity.RIGHT or Gravity.CENTER_VERTICAL)
                attributes = attributes.apply {
                    x = dp(right)
                    // From the middle of the panel to the middle of this, with the bars level.
                    y = dp(fit.middle) + dp(PANEL_BAR_TOP - barTop) + (dp(height) - dp(fit.panelHeight)) / 2
                    title = "App volume"
                }
            }
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                // Heard for touches on the other pieces too: those keep it open, so give them a moment.
                MotionEvent.ACTION_OUTSIDE -> {
                    if (this === panel && !touching) {
                        main.removeCallbacks(leftAlone)
                        main.postDelayed(leftAlone, OUTSIDE_MS)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    closeLater()
                }
                else -> {
                    touching = true
                    main.removeCallbacks(leftAlone) // never while a finger is on it
                }
            }
            return super.dispatchTouchEvent(e)
        }
    }

    private fun dp(v: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    /** What fits on a screen of this size, in dp: Android's own sizes, unless there is no room. */
    internal class Fit(screenWidth: Int, screenHeight: Int) {
        val barHeight = (screenHeight - PANEL_REST - 2 * MARGIN).coerceIn(MIN_BAR_HEIGHT, BAR_HEIGHT)
        val panelHeight = PANEL_REST + barHeight

        /** How far below the middle of the screen the panel is. */
        val middle = ((screenHeight - panelHeight) / 2 - MARGIN).coerceIn(0, MIDDLE)

        /** How many bars there is room for beside the panel. */
        val extraBars = (screenWidth - MARGIN - WIDTH) / (WIDTH + SPACING)
    }

    private companion object {
        const val POLL_MS = 500L
        const val LEFT_ALONE_MS = 3_000L
        const val OUTSIDE_MS = 60L

        // In dp.
        const val WIDTH = 60
        const val MARGIN = 8
        const val SPACING = 8
        const val BUTTON = 40
        const val BAR_WIDTH = 52
        const val BAR_HEIGHT = 250
        const val MIN_BAR_HEIGHT = 96
        const val BAR_PADDING = 10
        const val PANEL_BAR_TOP = 8 + BUTTON + 11
        
        /** The panel without its bar. */
        const val PANEL_REST = PANEL_BAR_TOP + 10 + BUTTON + 8 + BUTTON + 10

        /** How far below the middle of the screen Android's panel is. */
        const val MIDDLE = 62

        val SOUNDS = listOfNotNull(
            Sound(AudioManager.STREAM_VOICE_CALL, "Call", R.drawable.ic_call, R.drawable.ic_call),
            Sound(AudioManager.STREAM_RING, "Ring", R.drawable.ic_phone_ring, R.drawable.ic_phone_ring_off),
            // Until Android 14 notifications share the ring volume: a second bar for it would move with the first.
            Sound(AudioManager.STREAM_NOTIFICATION, "Notification", R.drawable.ic_ring, R.drawable.ic_ring_off)
                .takeIf { Build.VERSION.SDK_INT >= 34 },
            Sound(AudioManager.STREAM_ALARM, "Alarm", R.drawable.ic_alarm, R.drawable.ic_alarm_off),
        )

        val BLUETOOTH = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID,
        )
    }
}
