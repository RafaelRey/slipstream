package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class MacLookupTest {
    private val placeholder = "02:00:00:00:00:00"
    private val real = "4c:79:6e:da:29:4b"

    @Test
    fun placeholdersArePassedOverForARealAddress() {
        val lookup = MacLookup.through("app" to { placeholder }, "service" to { real })
        assertEquals(real.uppercase(), lookup.real)
        assertEquals("app placeholder, service real", lookup.summary())
    }

    @Test
    fun nothingIsAskedAfterARealAddress() {
        val lookup = MacLookup.through("service" to { real }, "dump" to { fail("asked").let { null } })
        assertEquals("service real", lookup.summary())
    }

    @Test
    fun withoutARealAddressThereIsNone() {
        val lookup = MacLookup.through("app" to { placeholder }, "service" to { null })
        assertNull(lookup.real)
        assertEquals("app placeholder, service missing", lookup.summary())
    }
}
