package io.github.channelramble.multiappaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVolumeBarsTest {

    @Test
    fun theButtonGoesUnderAndroidsSlider() {
        // As read from a Pixel 10 Pro XL.
        val place = AppVolumeBars.Place(934, 884, 1063, 1670, 1080, 2404, 345 / 160f)
        assertEquals(934, place.buttonX)
        assertEquals(1670 + 17, place.buttonY)
        assertEquals(934 - 146, place.barX(0))
        assertEquals(6, place.bars)
    }

    @Test
    fun aSliderOnTheLeftHasItsBarsOnTheRight() {
        val place = AppVolumeBars.Place(17, 884, 146, 1670, 1080, 2404, 345 / 160f)
        assertEquals(17, place.buttonX)
        assertEquals(17 + 146, place.barX(0))
        assertEquals(6, place.bars)
    }

    @Test
    fun everythingStaysOnTheScreenAndOffTheSlider() {
        val density = 2f
        // Sideways and on small screens, with the slider in the middle, at the top and at the bottom.
        for ((w, h) in listOf(1080 to 2400, 2400 to 1080, 640 to 1280, 1280 to 640)) {
            val height = minOf(730, h - 40)
            for (top in listOf(20, (h - height) / 2, h - 20 - height)) {
                val place = AppVolumeBars.Place(w - 136, top, w - 16, top + height, w, h, density)
                val at = "$w x $h, slider at $top"
                assertTrue(at, place.buttonY >= 0 && place.buttonY + place.width <= h)
                assertTrue(at, place.barY >= 0 && place.barY + place.pillHeight <= h)
                assertTrue(at, place.bars >= 2)
                val beside = place.buttonX + place.width <= w - 136
                assertTrue(at, beside || place.buttonY >= top + height || place.buttonY + place.width <= top)
            }
        }
    }
}
