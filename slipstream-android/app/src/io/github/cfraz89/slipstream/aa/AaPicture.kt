package io.github.cfraz89.slipstream.aa

import io.github.cfraz89.slipstream.ScreenStream
import kotlin.math.roundToInt

/** The part of Android Auto's coded frame that a view of [viewWidth] shows, in frame pixels. */
data class AaPicture(val frameWidth: Int, val frameHeight: Int, val width: Int, val height: Int, val viewWidth: Int) {
    val portrait get() = frameHeight > frameWidth

    private val maxDensityWithKeyboard = if (portrait) {
        minOf(width * 160 / MIN_PORTRAIT_WIDTH_DP_WITH_KEYBOARD, height * 160 / MIN_PORTRAIT_HEIGHT_DP_WITH_KEYBOARD)
    } else {
        minOf(width * 160 / MIN_LANDSCAPE_WIDTH_DP_WITH_KEYBOARD, height * 160 / MIN_LANDSCAPE_HEIGHT_DP_WITH_KEYBOARD)
    }

    /** Android Auto's density for [density], the device's. Scale 1 always has a keyboard. */
    fun density(density: Int): Int =
        minOf(ScreenStream.AA_DENSITY * width / viewWidth, maxDensityWithKeyboard) * density / ScreenStream.DENSITY

    fun hasKeyboard(density: Int) = density(density) <= maxDensityWithKeyboard

    companion object {
        /** Below these, Android Auto won't show a keyboard. Measured on 18.2. */
        private const val MIN_PORTRAIT_WIDTH_DP_WITH_KEYBOARD = 768
        private const val MIN_PORTRAIT_HEIGHT_DP_WITH_KEYBOARD = 1006
        private const val MIN_LANDSCAPE_WIDTH_DP_WITH_KEYBOARD = 800
        private const val MIN_LANDSCAPE_HEIGHT_DP_WITH_KEYBOARD = 432

        fun of(viewWidth: Int, viewHeight: Int): AaPicture {
            val (frameWidth, frameHeight) = if (viewHeight > viewWidth) 720 to 1280 else 1280 to 720
            val aspect = viewWidth.toFloat() / viewHeight
            return if (aspect > frameWidth.toFloat() / frameHeight) {
                AaPicture(frameWidth, frameHeight, frameWidth, (frameWidth / aspect).roundToInt(), viewWidth)
            } else {
                AaPicture(frameWidth, frameHeight, (frameHeight * aspect).roundToInt(), frameHeight, viewWidth)
            }
        }
    }
}
