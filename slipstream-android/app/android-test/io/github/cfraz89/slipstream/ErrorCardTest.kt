package io.github.cfraz89.slipstream

import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A failed service on the phone's home. */
@RunWith(AndroidJUnit4::class)
class ErrorCardTest {
    @get:Rule val screen = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** So the real service doesn't start and clear the failure. */
    @Before
    fun withoutPermissions() = check(!SlipstreamMode.ready(context)) { "permissions granted: the service would start" }

    @After
    fun reset() = Listening.set(context, Loadable.Loading)

    @Test
    fun aFailureShowsWhyUntilRetried() {
        Listening.failed(context, "Slipstream couldn't start", "Android refused: test")
        val home = instrumentation.startActivitySync(
            Intent(context, PhoneRemoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        try {
            screen.waitUntil(20_000) {
                runCatching { screen.onNodeWithText("Slipstream couldn't start").assertExists() }.isSuccess
            }
            screen.onNodeWithText("Android refused: test").assertExists()
            screen.onNodeWithText("Report issue").assertExists()
            screen.onNodeWithText("Ready to connect").assertDoesNotExist()
            screen.onNodeWithText("Retry").performClick()
            screen.waitUntil(5_000) { Listening.current !is Loadable.Failed }
        } finally {
            instrumentation.runOnMainSync { home.finish() }
        }
    }
}
