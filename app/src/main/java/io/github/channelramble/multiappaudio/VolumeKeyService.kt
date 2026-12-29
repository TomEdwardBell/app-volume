package io.github.channelramble.multiappaudio

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Puts [AppVolumeBars] beside Android's own volume slider, for as long as that is on screen.
 * An accessibility service is the only way an app without root is told that the slider is there, and
 * where. This one looks at the list of windows (their kind and place) and at the slider's own
 * comings and goings, never at what is in other windows. The volume buttons and the slider stay Android's.
 *
 * Android lists a window only once it has stopped moving, a third of a second late. To move with the
 * slider, this goes by the event the slider sends as it opens and puts the bars where it was last
 * time; the list then says where it really is. As the slider starts to leave, it sends another.
 */
class VolumeKeyService : AccessibilityService() {

    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val places by lazy { getSharedPreferences("slider", Context.MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private var bars: AppVolumeBars? = null

    /** The slider's window: which one it is, where its left edge is at rest, and how far along it is. */
    private var windowId = -1
    private var restLeft = 0
    private var opening = false
    private var openedAt = 0L
    private var arrived = false
    private var leaving = false

    override fun onServiceConnected() = listenToContent(false)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        close() // made again, in the new sizes and colours, when the slider next opens
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> if (isSlider(event)) opens(event)
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> if (event.packageName == SYSTEM_UI) moved(event)
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> if (event.windowChanges and CHANGES != 0) listed()
        }
    }

    private fun isSlider(event: AccessibilityEvent) =
        event.packageName == SYSTEM_UI && event.className?.contains("VolumeDialog") == true

    private fun opens(event: AccessibilityEvent) {
        windowId = event.windowId
        restLeft = Rect().also { event.source?.getBoundsInScreen(it) }.left
        main.removeCallbacks(settled)
        settling = null
        opening = true
        openedAt = SystemClock.uptimeMillis()
        arrived = false
        leaving = false
        listenToContent(true)
        lastPlace()?.let(::show)
        main.removeCallbacks(check)
        main.postDelayed(check, ARRIVE_MS)
    }

    /** The slider's frame changed: it is on its way out if that's no longer where it was at rest. */
    private fun moved(event: AccessibilityEvent) {
        if (!arrived) return
        val source = event.source?.takeIf { it.viewIdResourceName == SLIDER_ID } ?: return
        val left = Rect().also(source::getBoundsInScreen).left
        leaving = left != restLeft
        if (leaving) close() else if (bars == null) listed()
    }

    /** By now an opening slider has arrived, or it isn't there after all. */
    private val check = Runnable {
        opening = false
        if (!arrived) listed()
    }

    private fun listed() {
        val slider = slider()
        if (slider != null && (!sliding(slider) || !opening && !arrived)) {
            if (arrived && goingFrom(slider)) {
                leaving = true
                close()
            }
            if (leaving || slider == settling) return
            main.removeCallbacks(settled)
            settling = slider
            // Where it was last time, or else somewhere on its last few pixels in: wait for it to stop.
            if (slider == lastPlace()) settled.run() else main.postDelayed(settled, SETTLE_MS)
        } else if (!opening || slider == null && SystemClock.uptimeMillis() - openedAt > ENTER_MS) {
            close()
            if (slider == null) listenToContent(false)
        }
    }

    private var settling: Rect? = null
    private val settled = Runnable {
        val slider = settling ?: return@Runnable
        arrived = true
        remember(slider)
        show(slider)
    }

    /** Whether it has moved from its place at rest straight to the nearest side of the screen. */
    private fun goingFrom(slider: Rect): Boolean {
        val rest = settling ?: return false
        if (slider.top != rest.top || slider.bottom != rest.bottom) return false
        return if (rest.centerX() * 2 > screenBounds().width()) slider.left > rest.left && slider.right >= rest.right
        else slider.right < rest.right && slider.left <= rest.left
    }

    /** At rest the slider is clear of the screen's edges; on its way in or out it is cut off by one. */
    private fun sliding(slider: Rect) = slider.left <= 0 || slider.right >= screenBounds().width()

    /** Where Android's slider is, or null when it isn't listed. */
    private fun slider(): Rect? {
        val window = windows.find { it.id == windowId && it.type == AccessibilityWindowInfo.TYPE_SYSTEM } ?: return null
        return Rect().also(window::getBoundsInScreen).takeUnless { it.isEmpty }
    }

    private fun show(slider: Rect) {
        if (keyguard.isKeyguardLocked) return
        val open = bars ?: AppVolumeBars(ContextThemeWrapper(this, R.style.Theme_MultiAppAudio_Mixer)).also { bars = it }
        open.showBeside(slider)
    }

    private fun close() {
        main.removeCallbacks(check)
        main.removeCallbacks(settled)
        settling = null
        opening = false
        bars?.close()
        bars = null
    }

    private fun screenBounds() = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

    // The place differs with the screen's size and which way up it is.
    private fun screen() = screenBounds()
        .let { "${it.width()}x${it.height()}@${resources.displayMetrics.densityDpi}/${resources.configuration.layoutDirection}" }

    private fun lastPlace(): Rect? = places.getString(screen(), null)?.let(Rect::unflattenFromString)

    private fun remember(slider: Rect) {
        // Not while its list of ringer modes is out to the side.
        if (slider.width() > MAX_WIDTH_DP * resources.displayMetrics.density) return
        val place = slider.flattenToString()
        if (places.getString(screen(), null) != place) places.edit().putString(screen(), place).apply()
    }

    /** Every app's changes come with these, so only while the slider is there. */
    private fun listenToContent(on: Boolean) {
        val info = serviceInfo ?: return
        val types = if (on) EVENTS or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED else EVENTS
        if (info.eventTypes == types) return
        info.eventTypes = types
        serviceInfo = info
    }

    override fun onDestroy() {
        close()
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    private companion object {
        const val SYSTEM_UI = "com.android.systemui"
        const val SLIDER_ID = "$SYSTEM_UI:id/volume_dialog"
        const val EVENTS = AccessibilityEvent.TYPE_WINDOWS_CHANGED or AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        const val CHANGES = AccessibilityEvent.WINDOWS_CHANGE_ADDED or AccessibilityEvent.WINDOWS_CHANGE_REMOVED or
            AccessibilityEvent.WINDOWS_CHANGE_BOUNDS or AccessibilityEvent.WINDOWS_CHANGE_TITLE

        const val ARRIVE_MS = 1_000L
        /** While it opens, the slider can be missing from the list. */
        const val ENTER_MS = 400L
        const val SETTLE_MS = 500L
        const val MAX_WIDTH_DP = 100
    }
}
