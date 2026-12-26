package io.github.cfraz89.slipstream.scenarios

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import io.github.cfraz89.slipstream.scenarios.Device.NOT_PAIRED
import io.github.cfraz89.slipstream.scenarios.Device.PKG
import io.github.cfraz89.slipstream.scenarios.Device.assertServerIssue
import io.github.cfraz89.slipstream.scenarios.Device.awaitLog
import io.github.cfraz89.slipstream.scenarios.Device.freshInstall
import io.github.cfraz89.slipstream.scenarios.Device.mark
import io.github.cfraz89.slipstream.scenarios.Device.openApp
import io.github.cfraz89.slipstream.scenarios.Device.settings
import io.github.cfraz89.slipstream.scenarios.Device.sh
import io.github.cfraz89.slipstream.scenarios.Device.shows
import io.github.cfraz89.slipstream.scenarios.Device.stopServers
import io.github.cfraz89.slipstream.scenarios.Device.ui
import io.github.cfraz89.slipstream.scenarios.Device.waitFor
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WirelessPairingTest : Scenario() {
    @After
    fun disableDebugging() {
        sh("am force-stop $PKG")
        settings(developerOptions = true, wirelessDebugging = false)
    }

    @Test
    fun pairAndRestart() {
        tapPair()
        awaitLog("Opened wireless debugging")
        awaitLog("Opened the pairing dialog")
        awaitLog("Server connected")

        sh("am force-stop $PKG")
        stopServers()
        mark()
        openApp()
        awaitLog("Server connected")
    }

    @Test
    fun readerConnectingAfterSettingsHasDrawn() = pairWithSettingsAlreadyOpen()

    @Test
    fun readerFindsTheRowAboveWhereSettingsIs() = pairWithSettingsAlreadyOpen {
        // A fling is lost while the list still draws.
        waitFor("the list past the row") {
            UiScrollable(UiSelector().scrollable(true)).flingToEnd(MAX_FLINGS)
            shows(SETTINGS) && !shows(By.text("Wireless debugging"))
        }
    }

    private fun pairWithSettingsAlreadyOpen(prepare: () -> Unit = {}) {
        tapPair()
        sh("settings delete secure enabled_accessibility_services")
        waitFor("Settings") { shows(SETTINGS) }
        ui.waitForIdle()
        Thread.sleep(SETTLE_MS)
        check("Server connected" !in Device.logs()) { "Paired before the reader was turned off" }
        // The reader may have got as far as the pairing dialog.
        sh("am force-stop com.android.settings; am start -W -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS")
        waitFor("Settings again") { shows(SETTINGS) }
        ui.waitForIdle()
        prepare()
        mark()
        sh("settings put secure enabled_accessibility_services $READER")
        awaitLog("Server connected", LIST_WALK_MS)
    }

    /** Leaves the reader turned on, and Settings opening. */
    private fun tapPair() {
        freshInstall()
        enableDeveloperOptions()
        settings(developerOptions = true, wirelessDebugging = true)
        // Automatic pairing uses the reader when Slipstream can enable it.
        sh("pm grant $PKG android.permission.WRITE_SECURE_SETTINGS")
        check(Device.granted("android.permission.WRITE_SECURE_SETTINGS"))
        sh("pm grant $PKG android.permission.POST_NOTIFICATIONS")
        openApp()
        assertServerIssue(NOT_PAIRED)
        mark()
        val pair = ui.wait(Until.findObject(By.text("PAIR")), 10_000) ?: error("Missing Pair action")
        pair.click()
        waitFor("PairingReader enabled") { READER in sh("settings get secure enabled_accessibility_services") }
    }

    private companion object {
        const val READER = "$PKG/$PKG.PairingReader"
        val SETTINGS: BySelector = By.pkg("com.android.settings")
        const val SETTLE_MS = 5_000L
        const val MAX_FLINGS = 20
        /** Both ways through Developer options, a page at a time. */
        const val LIST_WALK_MS = 60_000L
    }

    // Writing the global setting alone can leave the Settings activity disabled.
    private fun enableDeveloperOptions() {
        fun disabled() = "DevelopmentSettingsDisabledActivity" in
            sh("cmd package resolve-activity --brief -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS")
        if (!disabled()) return
        settings(developerOptions = false, wirelessDebugging = false)
        sh("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; am start -W -a android.settings.DEVICE_INFO_SETTINGS")
        val build = By.text("Build number")
        waitFor("Build number") {
            if (!ui.hasObject(build)) ui.swipe(ui.displayWidth / 2, ui.displayHeight * 3 / 4, ui.displayWidth / 2, ui.displayHeight / 4, 20)
            ui.hasObject(build)
        }
        val point = ui.findObject(build).visibleCenter
        repeat(7) { ui.click(point.x, point.y) }
        waitFor("Developer options activity") { !disabled() }
        ui.pressHome()
    }
}
