package io.github.cfraz89.slipstream

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The hold across restarts, in the prefs Bluetooth has always kept it in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class HoldStoreTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("pause", Context.MODE_PRIVATE)

    @Test
    fun nothingHeldAtFirst() {
        assertNull(HoldStore(prefs).read())
    }

    @Test
    fun aHoldSurvivesANewStore() {
        HoldStore(prefs).write(Hold("00:11:22:33:44:55", 123_456L))
        assertEquals(Hold("00:11:22:33:44:55", 123_456L), HoldStore(prefs).read())
    }

    @Test
    fun clearingItForgetsIt() {
        HoldStore(prefs).write(Hold("00:11:22:33:44:55", 123_456L))
        HoldStore(prefs).write(null)
        assertNull(HoldStore(prefs).read())
    }

    /** As saved before HoldStore. */
    @Test
    fun readsTheExistingKeys() {
        prefs.edit().putString("held", "AA:BB:CC:DD:EE:FF").putLong("until", 42L).commit()
        assertEquals(Hold("AA:BB:CC:DD:EE:FF", 42L), HoldStore(prefs).read())
    }
}
