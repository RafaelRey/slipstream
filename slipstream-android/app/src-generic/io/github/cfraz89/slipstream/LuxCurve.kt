package io.github.cfraz89.slipstream

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/** Ambient light to backlight: Tideo Auto Brightness's default curve and smoothing (MIT). */
internal object LuxCurve {
    private const val ZONE1_END = 35.0
    private const val ZONE2_END = 10_000.0
    private const val FORM1_A = 5.0
    private const val FORM2_B = 8.8
    private const val FORM2_C = 18.0
    private const val EXPONENT = 0.33
    private const val MIN = 10.0
    private const val MAX = 255.0
    private val FORM2_A = FORM1_A * sqrt(ZONE1_END)
    private val FORM3_A = ZONE2_END * (MAX - zone2(ZONE2_END)) / MAX

    /** Relative change ignored at 0 lux, at [ZONE1_END], and in sun. */
    private const val DARK = 0.30
    private const val DIM = 0.25
    private const val BRIGHT = 0.08
    /** log10 lux where the threshold is halfway from [DIM] to [BRIGHT]. */
    private const val MID = 4.0
    private const val SLOPE = 2.1
    private const val DELTA = 1.8

    private fun zone2(lux: Double) =
        FORM2_A + FORM2_B * ((lux - FORM2_C).pow(EXPONENT) - (ZONE1_END - FORM2_C).pow(EXPONENT))

    /** As a window's screenBrightness. */
    fun brightness(lux: Double): Float {
        val level = when {
            lux < ZONE1_END -> FORM1_A * sqrt(lux)
            lux < ZONE2_END -> zone2(lux)
            else -> MAX * (1 - FORM3_A / lux)
        }
        return (level.coerceIn(MIN, MAX) / MAX).toFloat()
    }

    private fun threshold(lux: Double) =
        if (lux < ZONE1_END) DARK + (DIM - DARK) * lux / ZONE1_END
        else DIM + (BRIGHT - DIM) / (1 + exp(-SLOPE * (log10(lux + 1) - MID)))

    /** Ignores small changes; follows rises at once and falls over a few readings. */
    class Smoother {
        var lux = Double.NaN
            private set

        /** Whether [lux] moved. */
        fun add(reading: Float): Boolean {
            if (lux.isNaN()) {
                lux = reading.toDouble()
                return true
            }
            val change = abs(reading - lux) / (lux + 1)
            val threshold = threshold(lux)
            if (change < threshold) return false
            val alpha = 1 - exp(-DELTA * (change - threshold))
            lux = alpha * reading + (1 - alpha) * lux
            return true
        }
    }
}
