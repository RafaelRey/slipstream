package io.github.cfraz89.slipstream

import android.app.Application
import android.app.NotificationManager
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The steps reachable without pairing for real; pairing itself needs wireless debugging. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PairingTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun awaitingTheReaderBeginsOnceItRuns() {
        Pairing.awaitReader()
        assertEquals(Pairing.Step.AWAITING_READER, Pairing.step)
        assertTrue(Pairing.beginWhenReading)
        assertFalse(Pairing.waiting)
        assertFalse(Pairing.busy)
    }

    @Test
    fun beginningWaitsForACode() {
        val attempt = Pairing.attempt
        Pairing.begin(context)
        assertEquals(Pairing.Step.AWAITING_CODE, Pairing.step)
        assertTrue(Pairing.waiting)
        assertFalse(Pairing.busy)
        assertFalse(Pairing.beginWhenReading)
        assertEquals(attempt + 1, Pairing.attempt)
    }

    @Test
    fun beginningAsksForTheCodeAndOpensWirelessDebugging() {
        Pairing.begin(context)
        val notification = shadowOf(context.getSystemService(NotificationManager::class.java)!!).allNotifications.last()
        assertEquals(listOf("Enter code"), notification.actions.map { it.title.toString() })
        assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, shadowOf(context).nextStartedActivity.action)
    }

    @Test
    fun aCodeIsTriedThenPairedStartsAndReturnsToIdle() {
        var step = Pairing.next(Pairing.Step.IDLE, Pairing.Event.BEGIN)
        assertEquals(Pairing.Step.AWAITING_CODE, step)
        step = Pairing.next(step, Pairing.Event.CODE)
        assertEquals(Pairing.Step.PAIRING, step)
        step = Pairing.next(step, Pairing.Event.PAIRED)
        assertEquals(Pairing.Step.STARTING, step)
        assertEquals(Pairing.Step.IDLE, Pairing.next(step, Pairing.Event.STARTED))
    }

    @Test
    fun aFailedCodeWaitsForAnother() {
        assertEquals(Pairing.Step.AWAITING_CODE, Pairing.next(Pairing.Step.PAIRING, Pairing.Event.FAILED))
    }

    @Test
    fun aCodeWhileOneIsTriedIsIgnored() {
        for (step in listOf(Pairing.Step.PAIRING, Pairing.Step.STARTING)) {
            assertEquals(step, Pairing.next(step, Pairing.Event.CODE))
        }
    }

    @Test
    fun aCodeOtherwiseIsTried() {
        for (step in listOf(Pairing.Step.IDLE, Pairing.Step.AWAITING_READER, Pairing.Step.AWAITING_CODE)) {
            assertEquals("$step", Pairing.Step.PAIRING, Pairing.next(step, Pairing.Event.CODE))
        }
    }

    @Test
    fun awaitingTheReaderAndBeginningFromAnyStep() {
        for (step in Pairing.Step.entries) {
            assertEquals(Pairing.Step.AWAITING_READER, Pairing.next(step, Pairing.Event.AWAIT_READER))
            assertEquals(Pairing.Step.AWAITING_CODE, Pairing.next(step, Pairing.Event.BEGIN))
        }
    }

    @Test
    fun beginningAfterTheReaderLeavesAwaitingIt() {
        Pairing.awaitReader()
        Pairing.begin(context)
        assertFalse(Pairing.beginWhenReading)
    }
}
