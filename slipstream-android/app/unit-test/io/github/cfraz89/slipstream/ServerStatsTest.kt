package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerStatsTest {
    @Test
    fun eachTakeStartsAfresh() {
        val stats = ServerStats()
        stats.resized("a")
        stats.resized("b")
        stats.fitted(40)
        stats.fitted(12)
        stats.refused()
        assertEquals("2 task resizes (last b), slowest fit 40 ms, 1 touches refused", stats.take())
        assertEquals("0 task resizes, slowest fit 0 ms, 0 touches refused", stats.take())
    }
}
