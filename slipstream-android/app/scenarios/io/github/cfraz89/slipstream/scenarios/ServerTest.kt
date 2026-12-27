package io.github.cfraz89.slipstream.scenarios

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import io.github.cfraz89.slipstream.scenarios.Device.PERMISSIONS
import io.github.cfraz89.slipstream.scenarios.Device.PKG
import io.github.cfraz89.slipstream.scenarios.Device.SERVER_ISSUES
import io.github.cfraz89.slipstream.scenarios.Device.WIRELESS_DEBUGGING
import io.github.cfraz89.slipstream.scenarios.Device.apkPath
import io.github.cfraz89.slipstream.scenarios.Device.assertServerIssue
import io.github.cfraz89.slipstream.scenarios.Device.awaitClosed
import io.github.cfraz89.slipstream.scenarios.Device.awaitGone
import io.github.cfraz89.slipstream.scenarios.Device.awaitLog
import io.github.cfraz89.slipstream.scenarios.Device.connectedServer
import io.github.cfraz89.slipstream.scenarios.Device.freshInstall
import io.github.cfraz89.slipstream.scenarios.Device.granted
import io.github.cfraz89.slipstream.scenarios.Device.knock
import io.github.cfraz89.slipstream.scenarios.Device.logs
import io.github.cfraz89.slipstream.scenarios.Device.mark
import io.github.cfraz89.slipstream.scenarios.Device.openApp
import io.github.cfraz89.slipstream.scenarios.Device.sh
import io.github.cfraz89.slipstream.scenarios.Device.startServer
import io.github.cfraz89.slipstream.scenarios.Device.ui
import io.github.cfraz89.slipstream.scenarios.Device.waitFor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The shell server, started as ShellServer.command does over adb. */
@RunWith(AndroidJUnit4::class)
class ServerTest : Scenario() {
    @Before
    fun install() = freshInstall()

    @Test
    fun serverSetsUpTheApp() {
        connectedServer()
        assertFalse("refused", "Refused" in logs())
        openApp()
        SetupTest.REQUIRED.forEach { waitFor("$it granted") { granted(it) } }
        (SERVER_ISSUES + PERMISSIONS).forEach { awaitGone(it) }
        assertFalse("a permission dialog", ui.hasObject(By.pkg(SetupTest.CONTROLLER)))
    }

    @Test
    fun serverClearsAndroid13sCompanionAssociation() {
        assumeTrue("Android 13 only", Build.VERSION.SDK_INT == Build.VERSION_CODES.TIRAMISU)
        fun associated() = "mPackageName='com.android.shell'" in sh("dumpsys companiondevice")
        sh("cmd companiondevice associate 0 com.android.shell 02:73:6c:00:00:01")
        waitFor("an association") { associated() }
        connectedServer()
        assertFalse("still associated", associated())
    }

    @Test
    fun serverSurvivesUpdate() {
        connectedServer()
        val before = apkPath()
        mark()
        Device.install()
        val after = apkPath()
        assertNotEquals("the update's path", before, after)
        knock()
        awaitLog("Slipstream updated; server restarting from $after")
        awaitLog("Server connected")
    }

    @Test
    fun tokenlessServerAccepted() {
        mark()
        startServer(null)
        awaitLog("Server connected")
        assertFalse("refused", "Refused" in logs())
    }

    /** Issue #7. */
    @Test
    fun reinstalledServerRefused() {
        connectedServer()
        mark()
        freshInstall(stopServer = false)
        knock()
        assertRefused()
    }

    /** Issue #7. */
    @Test
    fun clearedServerRefused() {
        connectedServer()
        mark()
        sh("pm clear $PKG")
        knock()
        assertRefused()
    }

    /** The old server exits, and setup shows again. */
    private fun assertRefused() {
        awaitLog("Refused a server from an earlier install")
        awaitLog("Slipstream was reinstalled since this server started; exiting")
        awaitClosed()
        openApp()
        assertServerIssue(WIRELESS_DEBUGGING)
    }
}
