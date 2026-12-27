package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Test

/** The service notification, from the status and, outside a session, home's state. */
class NoticeTest {
    private val app = "Slipstream"

    private fun notice(home: HomeState, status: Status = Status("Connecting to Dash")) =
        Notice.of(session = false, app = app, status = status) { home }

    @Test
    fun inASessionTheAppOverItsStatusWithDisconnect() {
        val notice = Notice.of(session = true, app = app, status = Status("Streaming to Dash")) {
            throw AssertionError("home read in a session")
        }
        assertEquals(Notice(app, "Streaming to Dash", listOf(NoticeAction.DISCONNECT)), notice)
    }

    @Test
    fun outsideASessionItMirrorsHome() {
        val home = HomeState(HomeMode.WAITING, "Setup needed", "A\nB")
        assertEquals(Notice("Setup needed", "A\nB", listOf(NoticeAction.STOP)), notice(home))
    }

    @Test
    fun aFailureOffersRetryAndStop() {
        val home = HomeState(HomeMode.FAILED, "Couldn't connect", null)
        assertEquals(listOf(NoticeAction.RETRY, NoticeAction.STOP), notice(home, Status("Couldn't connect", true)).actions)
    }

    @Test
    fun itIsntReadyWhileLoading() {
        val loading = HomeState(HomeMode.LOADING, "", null)
        assertEquals("Starting", notice(loading, Status(SlipstreamService.WAITING)).text)
        assertEquals("Connecting to Dash", notice(loading).text)
    }

    @Test
    fun pausedOffersResume() {
        assertEquals(listOf(NoticeAction.RESUME), notice(HomeState(HomeMode.PAUSED, "Paused", "x")).actions)
    }

    @Test
    fun otherwiseOnlyStop() {
        for (mode in listOf(HomeMode.OFF, HomeMode.LOADING, HomeMode.WAITING, HomeMode.CONNECTING)) {
            assertEquals("$mode", listOf(NoticeAction.STOP), notice(HomeState(mode, "h", null)).actions)
        }
    }
}
