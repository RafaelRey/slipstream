package io.github.cfraz89.slipstream

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SharedTest {
    /** [read] in a composition's snapshot, taken before [create] runs. */
    private fun <S, T> readUnderWay(create: () -> S, read: (S) -> T): T {
        val composition = Snapshot.takeMutableSnapshot()
        try {
            val state = create()
            return composition.enter { read(state) }
        } finally {
            composition.dispose()
        }
    }

    @Test
    fun plainStateCantBeReadByACompositionUnderWay() {
        assertThrows(IllegalStateException::class.java) { readUnderWay({ mutableStateOf(1) }) { it.value } }
    }

    @Test
    fun sharedStateCan() {
        assertEquals(1, readUnderWay({ shared { mutableStateOf(1) } }) { it.value })
        assertEquals(1, readUnderWay({ shared { mutableStateMapOf("a" to 1) } }) { it["a"] ?: 1 })
    }

    @Test
    fun createdInsideACompositionItOutlivesIt() {
        val composition = Snapshot.takeMutableSnapshot()
        val state = composition.enter { shared { mutableStateOf(1) }.also { assertEquals(1, it.value) } }
        composition.dispose()
        state.value = 2
        assertEquals(2, state.value)
    }
}
