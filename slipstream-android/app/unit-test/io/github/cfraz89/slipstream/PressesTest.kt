package io.github.cfraz89.slipstream

import android.app.Application
import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PressesTest {
    private val performed = mutableListOf<Pair<Action, Boolean>>()
    private val presses = Presses(Handler(Looper.getMainLooper())) { action, down -> performed += action to down }
    private val cfmoto by lazy {
        Mappings.all(RuntimeEnvironment.getApplication()).first { it.id == "cfmoto-1000mtx-dpad" }
    }

    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun tap(action: Action) = listOf(action to true, action to false)

    @Test
    fun theCfmotoMiddleSelectsOnRelease() {
        presses.press(cfmoto, Input.VOICE, true)
        after(100)
        assertEquals(emptyList<Pair<Action, Boolean>>(), performed)
        presses.press(cfmoto, Input.VOICE, false)
        assertEquals(tap(Action.SELECT), performed)
    }

    @Test
    fun theCfmotoMiddleHeldGoesToTheNavbarAndNotSelect() {
        presses.press(cfmoto, Input.VOICE, true)
        after(LONG_MS)
        presses.press(cfmoto, Input.VOICE, false)
        after(1_000)
        assertEquals(tap(Action.NAVBAR), performed)
    }

    @Test
    fun cfmotoArrowsPassThroughAsHeld() {
        presses.press(cfmoto, Input.UP, true)
        after(LONG_MS * 2)
        assertEquals(listOf(Action.UP to true), performed)
        presses.press(cfmoto, Input.UP, false)
        assertEquals(listOf(Action.UP to true, Action.UP to false), performed)
    }

    @Test
    fun cfmotoSidesAreLeftAndRight() {
        assertEquals(Action.LEFT, cfmoto.action(Input.BACK))
        assertEquals(Action.RIGHT, cfmoto.action(Input.SELECT))
    }

    @Test
    fun directPassesEveryInputAsHeld() {
        for (input in Input.entries) {
            performed.clear()
            presses.press(Mappings.direct, input, true)
            presses.press(Mappings.direct, input, false)
            assertEquals(input.name, Mappings.direct.action(input).let { listOf(it to true, it to false) }, performed)
        }
    }

    @Test
    fun aDoublePressFiresItsActionAndNotTheSingle() {
        val mapping = Mapping("m", "m", mapOf(Input.SELECT to Action.SELECT), false, doublePress = mapOf(Input.SELECT to Action.BACK))
        presses.press(mapping, Input.SELECT, true)
        presses.press(mapping, Input.SELECT, false)
        after(100)
        presses.press(mapping, Input.SELECT, true)
        presses.press(mapping, Input.SELECT, false)
        after(1_000)
        assertEquals(tap(Action.BACK), performed)
    }

    @Test
    fun aSinglePressWaitsOutTheDouble() {
        val mapping = Mapping("m", "m", mapOf(Input.SELECT to Action.SELECT), false, doublePress = mapOf(Input.SELECT to Action.BACK))
        presses.press(mapping, Input.SELECT, true)
        presses.press(mapping, Input.SELECT, false)
        after(100)
        assertEquals(emptyList<Pair<Action, Boolean>>(), performed)
        after(DOUBLE_MS)
        assertEquals(tap(Action.SELECT), performed)
    }

    @Test
    fun anotherInputFlushesAPendingSingle() {
        val mapping = Mapping(
            "m", "m", mapOf(Input.SELECT to Action.SELECT, Input.UP to Action.UP), false,
            doublePress = mapOf(Input.SELECT to Action.BACK, Input.UP to Action.HOME),
        )
        presses.press(mapping, Input.SELECT, true)
        presses.press(mapping, Input.SELECT, false)
        presses.press(mapping, Input.UP, true)
        assertEquals(tap(Action.SELECT), performed)
    }

    private companion object {
        /** Presses' thresholds. */
        const val LONG_MS = 600L
        const val DOUBLE_MS = 300L
    }
}
