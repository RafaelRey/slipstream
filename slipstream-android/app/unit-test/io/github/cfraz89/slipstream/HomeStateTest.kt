package io.github.cfraz89.slipstream

import android.app.Application
import android.bluetooth.BluetoothManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The phone remote's home outside a session, which the notification mirrors. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class HomeStateTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val device by lazy {
        context.getSystemService(BluetoothManager::class.java)!!.adapter.getRemoteDevice("00:11:22:33:44:55")
    }

    private fun state(
        status: String = SlipstreamService.WAITING,
        retryable: Boolean = false,
        paused: Boolean = false,
        setup: Loadable<List<String>> = Loadable.Loaded(emptyList()),
        enabled: Boolean = true,
        pairing: String? = null,
        listening: Loadable<Unit> = Loadable.Loaded(Unit),
        disconnected: String? = null,
    ) = Home.state(
        context, status, retryable, device.takeIf { paused }, setup, listening, listOf("Dash"), enabled, pairing, disconnected,
    )

    private val stopped = Loadable.Failed(UserError("Slipstream stopped", "Android stopped it"))

    private fun issues(vararg texts: String) = Loadable.Loaded(texts.toList())

    @Test
    fun waitingWithNothingWrong() {
        val home = state()
        assertEquals(HomeMode.WAITING, home.mode)
        assertEquals(SlipstreamService.WAITING, home.headline)
        assertNull(home.action)
    }

    @Test
    fun aDeviceDisconnectedByHandIsntWaitedFor() {
        assertEquals("Waiting for Dash", state().hint)
        assertEquals(
            HomeState(HomeMode.WAITING, SlipstreamService.WAITING, "Disconnected from Dash"),
            state(disconnected = "Dash"),
        )
    }

    @Test
    fun setupStillBeingCheckedIsLoading() {
        assertEquals(HomeState(HomeMode.LOADING, "", null), state(setup = Loadable.Loading))
    }

    @Test
    fun aFailedSetupCheckShowsNoIssues() {
        assertEquals(state(), state(setup = Loadable.Failed(IllegalStateException())))
    }

    @Test
    fun aRetryableStatusFailsWithRetry() {
        val home = state("Couldn't connect", retryable = true)
        assertEquals(HomeState(HomeMode.FAILED, "Couldn't connect", null), home)
        assertEquals(HomeAction.RETRY, home.action)
    }

    @Test
    fun anyOtherStatusIsConnecting() {
        assertEquals(HomeState(HomeMode.CONNECTING, "Connecting to Dash", null), state("Connecting to Dash"))
    }

    @Test
    fun anEndedSessionIsWaitingAgain() {
        assertEquals(HomeMode.WAITING, state("Session ended: unplugged").mode)
    }

    @Test
    fun pairingShowsAsConnecting() {
        assertEquals(HomeState(HomeMode.CONNECTING, "Pairing with Dash", null), state(pairing = "Dash"))
    }

    @Test
    fun setupIssuesWhileWaiting() {
        assertEquals(HomeState(HomeMode.WAITING, "Setup needed", "A\nB"), state(setup = issues("A", "B")))
    }

    @Test
    fun blockedInputOnlyWarns() {
        assertEquals(state(), state(setup = Loadable.Loaded(SetupIssue.blocking(listOf(SetupIssue.INPUT_BLOCKED)))))
        assertEquals(
            state(setup = issues(SetupIssue.VPN.text)),
            state(setup = Loadable.Loaded(SetupIssue.blocking(listOf(SetupIssue.INPUT_BLOCKED, SetupIssue.VPN)))),
        )
    }

    @Test
    fun refusedBlockOnlyWarns() {
        assertEquals(state(), state(setup = Loadable.Loaded(SetupIssue.blocking(listOf(SetupIssue.BLOCK_REFUSED)))))
    }

    @Test
    fun pausedOffersResume() {
        val home = state(paused = true)
        assertEquals(HomeMode.PAUSED, home.mode)
        assertEquals(HomeAction.RESUME, home.action)
    }

    @Test
    fun notListeningYetIsStarting() {
        assertEquals(HomeState(HomeMode.LOADING, "Starting", null), state(listening = Loadable.Loading))
    }

    @Test
    fun failingToListenIsAnErrorWithRetry() {
        val home = state(listening = stopped)
        assertEquals(HomeState(HomeMode.FAILED, "Slipstream stopped", "Android stopped it"), home)
        assertEquals(HomeAction.RETRY, home.action)
    }

    /** Bluetooth off or missing permissions, say. */
    @Test
    fun aSetupIssueExplainsNotListening() {
        assertEquals("Setup needed", state(setup = issues("A"), listening = Loadable.Loading).headline)
    }

    /** Loading, then disabled, then not listening, then paused, then failed, then connecting, then pairing, then issues. */
    @Test
    fun precedence() {
        assertEquals(HomeMode.OFF, state(enabled = false, listening = stopped).mode)
        assertEquals("Slipstream stopped", state("x", true, true, issues("A"), pairing = "p", listening = stopped).headline)
        assertEquals(HomeMode.LOADING, state("x", true, true, Loadable.Loading, enabled = false, pairing = "p").mode)
        assertEquals(HomeMode.OFF, state("x", true, true, issues("A"), enabled = false, pairing = "p").mode)
        assertEquals(HomeMode.PAUSED, state("x", true, true, issues("A"), pairing = "p").mode)
        assertEquals(HomeMode.FAILED, state("x", true, false, issues("A"), pairing = "p").mode)
        assertEquals(HomeState(HomeMode.CONNECTING, "x", null), state("x", false, false, issues("A"), pairing = "p"))
        assertEquals(HomeState(HomeMode.CONNECTING, "Pairing with p", null), state(setup = issues("A"), pairing = "p"))
    }
}
