package io.github.cfraz89.slipstream.scenarios

import android.Manifest
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import androidx.test.platform.app.InstrumentationRegistry
import io.github.cfraz89.slipstream.scenarios.Device.DEVELOPER_OPTIONS
import io.github.cfraz89.slipstream.scenarios.Device.NOT_PAIRED
import io.github.cfraz89.slipstream.scenarios.Device.PERMISSIONS
import io.github.cfraz89.slipstream.scenarios.Device.SERVER_ISSUES
import io.github.cfraz89.slipstream.scenarios.Device.WIRELESS_DEBUGGING
import io.github.cfraz89.slipstream.scenarios.Device.assertServerIssue
import io.github.cfraz89.slipstream.scenarios.Device.awaitGone
import io.github.cfraz89.slipstream.scenarios.Device.awaitLog
import io.github.cfraz89.slipstream.scenarios.Device.awaitText
import io.github.cfraz89.slipstream.scenarios.Device.freshInstall
import io.github.cfraz89.slipstream.scenarios.Device.granted
import io.github.cfraz89.slipstream.scenarios.Device.mark
import io.github.cfraz89.slipstream.scenarios.Device.openApp
import io.github.cfraz89.slipstream.scenarios.Device.setPaired
import io.github.cfraz89.slipstream.scenarios.Device.settings
import io.github.cfraz89.slipstream.scenarios.Device.sh
import io.github.cfraz89.slipstream.scenarios.Device.ui
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import java.util.regex.Pattern

/** What a fresh install, with no server, asks for. */
@RunWith(AndroidJUnit4::class)
class SetupTest : Scenario() {
    @Before
    fun install() {
        freshInstall()
        Device.stopServers()
        check(!Device.listening()) { "shell server still listening after reinstall" }
        REQUIRED.forEach {
            val result = sh("pm revoke ${Device.PKG} $it")
            check(!granted(it)) { "$it still granted after revoke: $result" }
        }
    }

    @Test
    fun developerOptionsOff() {
        settings(developerOptions = false, wirelessDebugging = false)
        openApp()
        // Android 17 hides the setting from apps.
        assertServerIssue(if (Build.VERSION.SDK_INT >= 37) WIRELESS_DEBUGGING else DEVELOPER_OPTIONS)
        awaitPermissionsIssue()
    }

    @Test
    fun wirelessDebuggingOff() {
        openApp()
        assertServerIssue(WIRELESS_DEBUGGING)
    }

    @Test
    fun notPaired() {
        settings(developerOptions = true, wirelessDebugging = true)
        openApp()
        assertServerIssue(NOT_PAIRED)
    }

    /** Over adb's classic port, open as run.sh leaves it; the emulator's adbd takes any key. */
    @Test
    fun pairedAppStartsServer() {
        setPaired()
        mark()
        openApp()
        awaitLog("Server connected")
        (SERVER_ISSUES + PERMISSIONS).forEach { awaitGone(it) }
    }

    @Test
    fun allowPromptsForPermissions() {
        mark()
        openApp()
        try {
            awaitPermissionsIssue()
        } catch (failure: AssertionError) {
            throw AssertionError(
                "Permission state ${REQUIRED.associateWith(::granted)}, listening=${Device.listening()}, " +
                    "screen=${ui.findObjects(By.text(Pattern.compile(".+"))).map { "${it.text} ${it.visibleBounds}" }}, " +
                    "logs=${Device.logs()}",
                failure,
            )
        }
        val setupAllow = By.text(Pattern.compile("(?i).*allow.*"))
        ui.wait(Until.findObject(setupAllow), 2_000)?.click() ?: run {
            val issue = ui.wait(Until.findObject(By.text(PERMISSIONS)), 5_000)
                ?: error("Missing permissions row")
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            val rowAction = ui.findObjects(By.clickable(true))
                .filter {
                    it.visibleBounds.left > issue.visibleBounds.right &&
                        abs(it.visibleCenter.y - issue.visibleCenter.y) <= (26 * density).toInt()
                }
                .minByOrNull { it.visibleBounds.left - issue.visibleBounds.right }
            if (rowAction != null) {
                rowAction.click()
            } else {
                ui.click(issue.visibleBounds.right + (76 * density).toInt(), issue.visibleCenter.y)
            }
        }
        // A dialog per permission group.
        val allow = By.res(Pattern.compile(".*:id/permission_allow.*_button"))
        var answered = 0
        val clicked = mutableListOf<String>()
        while (answered < 10) {
            var button = ui.wait(Until.findObject(allow), 5_000)
            if (button == null && answered == 0) {
                // The panel may have moved under the first tap.
                ui.findObject(setupAllow)?.click()
                button = ui.wait(Until.findObject(allow), 5_000)
            }
            if (button == null) break
            try {
                clicked += "${button.resourceName}: ${button.text}"
                button.click()
                answered++
            } catch (_: StaleObjectException) {
            }
            ui.waitForIdle()
        }
        assertTrue(
            "no permission dialog; screen=${ui.findObjects(By.text(Pattern.compile(".+"))).map { "${it.text} ${it.visibleBounds}" }}; " +
                "permission=${ui.findObjects(By.res(Pattern.compile(".*permission.*"))).map { "${it.text} (${it.resourceName})" }}",
            answered > 0,
        )
        val media = if (Build.VERSION.SDK_INT >= 34) {
            granted(Manifest.permission.READ_MEDIA_IMAGES) ||
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        } else {
            granted(Manifest.permission.READ_MEDIA_IMAGES)
        }
        REQUIRED.filterNot {
            it == Manifest.permission.READ_MEDIA_IMAGES ||
                it == Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        }.forEach { assertTrue("$it granted; clicked=$clicked", granted(it)) }
        if (media) {
            awaitGone(PERMISSIONS)
        } else {
            ui.pressBack()
            awaitText(PERMISSIONS)
        }
    }

    private fun awaitPermissionsIssue() {
        val permissions = By.text(PERMISSIONS)
        val serverIssue = By.text(Pattern.compile("${Pattern.quote(DEVELOPER_OPTIONS)}|${Pattern.quote(WIRELESS_DEBUGGING)}"))
        repeat(4) {
            if (ui.hasObject(permissions)) return
            val visible = ui.wait(Until.findObject(serverIssue), 2_000) ?: return@repeat
            ui.swipe(
                visible.visibleCenter.x,
                ui.displayHeight * 3 / 4,
                visible.visibleCenter.x,
                ui.displayHeight / 4,
                20,
            )
            ui.waitForIdle()
        }
        awaitText(PERMISSIONS)
    }

    companion object {
        const val CONTROLLER = "com.android.permissioncontroller"

        /** SettingsActivity.PERMISSIONS. */
        val REQUIRED = listOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.NEARBY_WIFI_DEVICES,
            Manifest.permission.POST_NOTIFICATIONS,
        ) + if (Build.VERSION.SDK_INT >= 34) {
            listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
        } else {
            listOf(Manifest.permission.READ_MEDIA_IMAGES)
        }
    }
}
