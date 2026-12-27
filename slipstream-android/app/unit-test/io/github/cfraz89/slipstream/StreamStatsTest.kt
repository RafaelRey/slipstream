package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamStatsTest {
    private val stats = StreamStats(since = 1_000)

    @Test
    fun framesAreRatesOverTheInterval() {
        repeat(20) { stats.drawn(1_000L + it) }
        repeat(10) { stats.encoded(1_100L + it * 100) }
        assertEquals("display 10.0 fps, encoder 5.0 fps, longest gap 100 ms; no touches", stats.take(3_000))
    }

    @Test
    fun eachIntervalStartsAfresh() {
        stats.drawn(1_500)
        stats.touch(Touch.DOWN, delivered = false, from = 1_500, now = 1_510)
        stats.take(2_000)
        assertEquals("display 0.0 fps, encoder 0.0 fps, longest gap 0 ms; no touches", stats.take(3_000))
    }

    @Test
    fun aGapSpansIntervals() {
        stats.encoded(1_100)
        stats.take(2_000)
        stats.encoded(2_600)
        assertEquals("display 0.0 fps, encoder 1.0 fps, longest gap 1500 ms; no touches", stats.take(3_000))
    }

    @Test
    fun aTapIsTimedToTheNextFrame() {
        stats.touch(Touch.DOWN, delivered = true, from = 1_100, now = 1_102)
        stats.drawn(1_110)
        stats.touch(Touch.UP, delivered = true, from = 1_200, now = 1_207)
        stats.drawn(1_907)
        stats.drawn(2_000)
        assertEquals(
            "display 3.0 fps, encoder 0.0 fps, longest gap 0 ms; " +
                "1 presses, 0 touch events lost, slowest delivery 7 ms, slowest redraw after a lift 700 ms",
            stats.take(2_000),
        )
    }

    @Test
    fun aTapStillWaitingCarriesOver() {
        stats.touch(Touch.UP, delivered = true, from = 1_500, now = 1_500)
        stats.take(2_000)
        assertEquals(
            "display 0.0 fps, encoder 0.0 fps, longest gap 0 ms; " +
                "0 presses, 0 touch events lost, slowest delivery 0 ms, slowest redraw after a lift 0 ms, unanswered for 1500 ms",
            stats.take(3_000),
        )
    }

    @Test
    fun aLostLiftAwaitsNothing() {
        stats.touch(Touch.DOWN, delivered = false, from = 1_100, now = 1_100)
        stats.touch(Touch.UP, delivered = false, from = 1_200, now = 1_200)
        assertEquals(
            "display 0.0 fps, encoder 0.0 fps, longest gap 0 ms; " +
                "1 presses, 2 touch events lost, slowest delivery 0 ms, slowest redraw after a lift 0 ms",
            stats.take(2_000),
        )
    }
}
