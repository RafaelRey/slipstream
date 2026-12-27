package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneAddressTest {
    private val placeholder = "02:00:00:00:00:00"
    private val real = "4C:79:6E:DA:29:4B"
    private val other = "4C:79:6E:DA:29:4C"

    @Test
    fun aPlaceholderIsPassedOverForARealAddress() {
        assertEquals(real, PhoneAddress(adapter = real, setting = placeholder, saved = placeholder).real)
        assertEquals(real, PhoneAddress(adapter = placeholder, setting = real, saved = null).real)
        assertEquals(real, PhoneAddress(adapter = null, setting = null, saved = real).real)
    }

    @Test
    fun theAdaptersAddressWinsOverTheOthers() {
        assertEquals(real, PhoneAddress(adapter = real, setting = other, saved = other).real)
    }

    @Test
    fun withoutARealAddressThereIsNone() {
        assertNull(PhoneAddress(adapter = "", setting = "null", saved = placeholder).real)
    }

    @Test
    fun theSummarySaysWhatEachSourceGaveWithoutTheAddress() {
        val summary = PhoneAddress(adapter = real, setting = placeholder, saved = other).summary()
        assertEquals("adapter real, setting placeholder, saved real but different", summary)
        assertFalse(real in summary)
        assertEquals("adapter missing, setting malformed, saved missing", PhoneAddress(null, "error", null).summary())
    }

    @Test
    fun caseAloneIsNotADifference() {
        assertEquals("adapter real, setting real, saved missing", PhoneAddress(real, real.lowercase(), null).summary())
    }
}
