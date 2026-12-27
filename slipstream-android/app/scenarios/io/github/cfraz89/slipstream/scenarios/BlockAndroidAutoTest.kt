package io.github.cfraz89.slipstream.scenarios

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import io.github.cfraz89.slipstream.scenarios.Device.PKG
import io.github.cfraz89.slipstream.scenarios.Device.awaitLog
import io.github.cfraz89.slipstream.scenarios.Device.connectedServer
import io.github.cfraz89.slipstream.scenarios.Device.freshInstall
import io.github.cfraz89.slipstream.scenarios.Device.mark
import io.github.cfraz89.slipstream.scenarios.Device.ok
import io.github.cfraz89.slipstream.scenarios.Device.openApp
import io.github.cfraz89.slipstream.scenarios.Device.setBlockAndroidAuto
import io.github.cfraz89.slipstream.scenarios.Device.sh
import io.github.cfraz89.slipstream.scenarios.Device.ui
import io.github.cfraz89.slipstream.scenarios.Device.waitFor
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** With the setting on, Android Auto is kept off Bluetooth while Slipstream listens, and only then. */
@RunWith(AndroidJUnit4::class)
class BlockAndroidAutoTest : Scenario() {
    @Before
    fun install() {
        assumeTrue("Android Auto installed", ok("pm path $ANDROID_AUTO"))
        sh("svc bluetooth enable; appops set --uid $ANDROID_AUTO BLUETOOTH_CONNECT allow")
        waitFor("Bluetooth") { sh("settings get global bluetooth_on").trim() == "1" }
        freshInstall()
    }

    @After
    fun allow() {
        sh("appops set --uid $ANDROID_AUTO BLUETOOTH_CONNECT allow")
    }

    @Test
    fun offByDefault() {
        connectedServer()
        openApp()
        waitFor("Slipstream to listen") { "isForeground=true" in sh("dumpsys activity services $PKG/.SlipstreamService") }
        // The service blocks as it starts, and every 2 s after.
        Thread.sleep(5_000)
        assertFalse("blocked", blocked())
    }

    @Test
    fun blockedUntilUninstalled() {
        listenBlocking()
        mark()
        sh("pm uninstall $PKG")
        awaitLog("$ANDROID_AUTO's BLUETOOTH_CONNECT to allow", LINGER_MS)
        assertFalse("still blocked", blocked())
    }

    /** Well before the server would lift it for a dead app. */
    @Test
    fun unblockedWhileDisabled() {
        listenBlocking()
        toggleSlipstream()
        waitFor("Android Auto unblocked", 10_000) { !blocked() }
        openApp()
        toggleSlipstream()
        waitFor("Android Auto blocked again") { blocked() }
    }

    /** As Android does when it syncs permissions. */
    @Test
    fun blockedAgainAfterAReset() {
        listenBlocking()
        repeat(3) {
            sh("appops set --uid $ANDROID_AUTO BLUETOOTH_CONNECT allow")
            waitFor("Android Auto blocked again", 5_000) { blocked() }
        }
    }

    private fun listenBlocking() {
        setBlockAndroidAuto()
        connectedServer()
        openApp()
        waitFor("Android Auto blocked") { blocked() }
    }

    private fun toggleSlipstream() = waitFor("the Enabled switch") {
        try {
            ui.findObject(By.desc("Enabled"))?.click() != null
        } catch (_: StaleObjectException) {
            false
        }
    }

    private fun blocked() = "ignore" in sh("appops get --uid $ANDROID_AUTO BLUETOOTH_CONNECT").lines().first()

    private companion object {
        const val ANDROID_AUTO = "com.google.android.projection.gearhead"
        /** The server allows it a minute after the app dies. */
        const val LINGER_MS = 80_000L
    }
}
