package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Test

class AndroidAutoBlockTest {
    @Test
    fun disablesOnlyWhereOpsAreRefused() {
        assertEquals(AndroidAutoBlock.BLUETOOTH, AndroidAutoBlock.of(maySetOps = true, mayDisable = true))
        assertEquals(AndroidAutoBlock.BLUETOOTH, AndroidAutoBlock.of(maySetOps = true, mayDisable = false))
        assertEquals(AndroidAutoBlock.DISABLE, AndroidAutoBlock.of(maySetOps = false, mayDisable = true))
        assertEquals(AndroidAutoBlock.REFUSED, AndroidAutoBlock.of(maySetOps = false, mayDisable = false))
    }
}
