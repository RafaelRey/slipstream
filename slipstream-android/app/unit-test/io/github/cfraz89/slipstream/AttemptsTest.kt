package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AttemptsTest {
    /** Those made in [ms], asked every 250 ms. */
    private fun tries(ms: Long, goal: (Long) -> String): List<Long> {
        var last: Attempts<String>? = null
        return (0 until ms step 250).filter { now ->
            Attempts.next(last, goal(now), now)?.also { last = it } != null
        }
    }

    @Test
    fun aRefusedGoalIsTriedEagerlyThenSeldom() {
        val made = tries(20_000) { "a" }
        assertEquals((0L until 2_000 step 250).toList(), made.take(8))
        assertEquals(listOf(6_750L, 11_750L, 16_750L), made.drop(8))
    }

    @Test
    fun aNewGoalIsTriedAtOnce() {
        val refused = Attempts("a", 100, 1_000)
        assertNull(Attempts.next(refused, "a", 1_250))
        assertNotNull(Attempts.next(refused, "b", 1_250))
    }
}
