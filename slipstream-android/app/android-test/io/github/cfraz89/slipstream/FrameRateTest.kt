package io.github.cfraz89.slipstream

import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** An app that redraws without pause. */
@RunWith(AndroidJUnit4::class)
class FrameRateTest {
    @get:Rule val home = HomeDisplay()

    @After
    fun wake() {
        home.sh("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
        DeviceDisplay.goHome(home.context)
    }

    @Test
    fun theDisplayDrawsWithThePhoneAsleep() {
        assumeTrue("Android 13 has no VirtualDevice display", Build.VERSION.SDK_INT >= 34)
        home.sh("am start --display ${Shell.displayId} -n $ANIMATED")
        home.waitFor(ANIMATED) { home.taskVisible(ANIMATED) }
        val awake = fps()
        home.sh("input keyevent KEYCODE_SLEEP")
        val phone = home.context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        home.waitFor("the phone's screen to go off") { phone.state != Display.STATE_ON }
        val asleep = fps()
        val rates = "$awake fps awake, $asleep fps with the phone's screen in state ${phone.state}"
        Log.i("FrameRateTest", rates)
        assertTrue(rates, awake >= MIN_FPS && asleep >= MIN_FPS)
    }

    private fun fps(): Float {
        Thread.sleep(SETTLE_MS)
        val before = HomeDisplay.frames.get()
        Thread.sleep(MEASURE_S * 1000L)
        assertTrue("$ANIMATED closed", home.taskVisible(ANIMATED))
        return (HomeDisplay.frames.get() - before) / MEASURE_S.toFloat()
    }

    private companion object {
        const val ANIMATED = "$APP_ID.test/$APP_ID.AnimatedActivity"
        const val SETTLE_MS = 2_000L
        const val MEASURE_S = 4
        /** Low enough for CI's software rendering. */
        const val MIN_FPS = 5
    }
}
