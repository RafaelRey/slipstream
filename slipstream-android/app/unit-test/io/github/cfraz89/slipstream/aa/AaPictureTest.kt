package io.github.cfraz89.slipstream.aa

import io.github.cfraz89.slipstream.ScreenStream.Companion.DENSITY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AaPictureTest {
    private val bike = AaPicture.of(800, 1056)

    @Test
    fun aPictureFillsTheFrameInTheViewsShape() {
        assertEquals(AaPicture(720, 1280, 720, 950, 800), bike)
        assertEquals(AaPicture(1280, 720, 1200, 720, 800), AaPicture.of(800, 480))
    }

    @Test
    fun scaleOneHasAKeyboardOnAnyScreen() {
        for ((width, height) in listOf(800 to 1056, 800 to 480, 1024 to 600, 1920 to 720, 600 to 1024, 480 to 480)) {
            assertTrue("${width}x$height", AaPicture.of(width, height).hasKeyboard(DENSITY))
        }
    }

    @Test
    fun theBikeKeepsItsKeyboardUpToScaleOne() {
        assertEquals(150, bike.density(DENSITY))
        assertTrue(bike.hasKeyboard(DENSITY * 75 / 100))
        assertFalse(bike.hasKeyboard(DENSITY * 125 / 100))
    }

    @Test
    fun aLargeScreenHasRoomToScaleUp() {
        val large = AaPicture.of(1920, 1080)
        assertEquals(133, large.density(DENSITY))
        assertTrue(large.hasKeyboard(DENSITY * 150 / 100))
        assertFalse(large.hasKeyboard(DENSITY * 200 / 100))
    }
}
