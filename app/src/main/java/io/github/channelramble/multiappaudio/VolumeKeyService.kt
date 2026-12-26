package io.github.channelramble.multiappaudio

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Makes the phone's volume buttons open [VolumeSidePanel] instead of Android's own slider.
 * An accessibility service is the only way an app without root is given those buttons. It asks for
 * key presses and nothing else: no screen content and no events.
 *
 * The buttons still change the phone's volume. They are left to Android on the lock screen, in
 * calls, while something rings or an alarm sounds, and while a camera is open (shutter button).
 */
class VolumeKeyService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val camerasInUse = HashSet<String>()
    private var panel: VolumeSidePanel? = null

    /** The button held down now that this service took, or 0. */
    private var heldKey = 0

    private val cameras = object : CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(cameraId: String) { camerasInUse += cameraId }
        override fun onCameraAvailable(cameraId: String) { camerasInUse -= cameraId }
    }

    private val repeat = object : Runnable {
        override fun run() {
            if (heldKey == 0) return
            step()
            main.postDelayed(this, REPEAT_MS)
        }
    }

    override fun onServiceConnected() {
        getSystemService(CameraManager::class.java).registerAvailabilityCallback(cameras, main)
    }

    override fun onDestroy() {
        main.removeCallbacks(repeat)
        getSystemService(CameraManager::class.java).unregisterAvailabilityCallback(cameras)
        panel?.close()
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (key != KeyEvent.KEYCODE_VOLUME_UP && key != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (event.action == KeyEvent.ACTION_UP) {
            if (key != heldKey) return false
            heldKey = 0
            main.removeCallbacks(repeat)
            return true
        }
        if (leaveToAndroid()) return false
        heldKey = key
        main.removeCallbacks(repeat)
        step()
        main.postDelayed(repeat, HOLD_MS)
        return true
    }

    private fun leaveToAndroid() = keyguard.isKeyguardLocked ||
        audio.mode != AudioManager.MODE_NORMAL ||
        camerasInUse.isNotEmpty() ||
        audio.activePlaybackConfigurations.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    private fun step() {
        // Goes to whatever the buttons would control, a cast speaker included; no slider of Android's.
        audio.adjustVolume(if (heldKey == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
        val open = panel?.takeIf { it.open }
            ?: VolumeSidePanel(themed(), ::openSoundSettings).also { it.show(); panel = it }
        open.volumeKeyPressed()
    }

    /** Android's own sound pop-up, with the output device, spatial audio and captions. */
    private fun openSoundSettings() {
        val popUp = Intent(Settings.Panel.ACTION_VOLUME)
        // SystemUI shows it from Android 14; before that it is a screen of Settings.
        if (Build.VERSION.SDK_INT >= 34) sendBroadcast(popUp.setPackage("com.android.systemui"))
        else startActivity(popUp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun themed() = ContextThemeWrapper(this, R.style.Theme_MultiAppAudio_Mixer)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    private companion object {
        const val HOLD_MS = 400L
        const val REPEAT_MS = 80L
    }
}
