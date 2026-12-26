package io.github.channelramble.multiappaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeSidePanelTest {

    @Test
    fun aPhoneHeldUprightGetsAndroidsOwnSizes() {
        val fit = VolumeSidePanel.Fit(screenWidth = 411, screenHeight = 914)
        assertEquals(250, fit.barHeight)
        assertEquals(62, fit.middle)
        assertEquals(5, fit.extraBars)
    }

    @Test
    fun thePanelStaysOnEveryScreen() {
        // Upright, sideways, a fold's inner screen, and the largest display size.
        for ((w, h) in listOf(411 to 914, 914 to 411, 501 to 1115, 1115 to 501, 841 to 701, 320 to 640, 640 to 320)) {
            val fit = VolumeSidePanel.Fit(w, h)
            assertTrue("$w x $h", h / 2 + fit.middle + fit.panelHeight / 2 <= h)
            assertTrue("$w x $h", fit.extraBars >= 3)
        }
    }
}
