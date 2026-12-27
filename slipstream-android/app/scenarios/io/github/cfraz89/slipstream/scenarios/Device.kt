package io.github.cfraz89.slipstream.scenarios

import android.app.UiAutomation
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.util.UUID
import java.util.regex.Pattern

/** The device as adb's shell user, and Slipstream on it. */
object Device {
    const val PKG = "io.github.cfraz89.slipstream"
    private const val PORT = 47231
    /** Fits run.sh's report. */
    private const val LOG_LINES = 25

    /** SetupIssue's texts while the server is down. */
    const val DEVELOPER_OPTIONS = "Developer options off"
    const val WIRELESS_DEBUGGING = "Wireless debugging off"
    const val NOT_PAIRED = "Not paired with wireless debugging"
    const val SERVER_STOPPED = "Slipstream's service not running"
    val SERVER_ISSUES = listOf(DEVELOPER_OPTIONS, WIRELESS_DEBUGGING, NOT_PAIRED, SERVER_STOPPED)
    const val PERMISSIONS = "Slipstream needs permissions"

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val ui: UiDevice by lazy {
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        UiDevice.getInstance(instrumentation)
    }

    /** Pushed there by run.sh. */
    private val apk: String
        get() = InstrumentationRegistry.getArguments().getString("apk", "/data/local/tmp/slipstream.apk")

    /** [script] through sh as the shell user; its output. */
    fun sh(script: String): String {
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val (out, input) = automation.executeShellCommandRw("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write("$script\n".toByteArray()) }
        return ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes().decodeToString() }
    }

    fun ok(script: String) = sh("($script) >/dev/null 2>&1 && echo ok").trim() == "ok"

    fun waitFor(what: String, timeoutMs: Long = 20_000, check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (!check()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError("Timed out waiting for $what")
            Thread.sleep(250)
        }
    }

    private var mark = ""

    /** Starts [logs] from here. */
    fun mark() {
        mark = "scenarios mark ${UUID.randomUUID()}"
        sh("log -t slipstream '$mark'")
    }

    /** The app's and the server's, both tagged slipstream. */
    fun logs(): String = sh("logcat -d -s slipstream").substringAfter(mark, "")

    fun awaitLog(text: String, timeoutMs: Long = 20_000) = try {
        waitFor("\"$text\" in the log", timeoutMs) { text in logs() }
    } catch (failure: AssertionError) {
        throw AssertionError("${failure.message}:\n${logs().trim().lines().takeLast(LOG_LINES).joinToString("\n")}", failure)
    }

    fun install() = assertTrue("installed $apk", "Success" in sh("pm install -r -t $apk 2>&1"))

    fun freshInstall(stopServer: Boolean = true) {
        if (stopServer) stopServers()
        sh("pm uninstall $PKG")
        install()
    }

    fun apkPath(): String = sh("pm path $PKG").lineSequence().first { it.startsWith("package:") }.removePrefix("package:")

    fun settings(developerOptions: Boolean, wirelessDebugging: Boolean) {
        if (wirelessDebugging) connectWifi()
        val developer = if (developerOptions) 1 else 0
        val wireless = if (wirelessDebugging) 1 else 0
        sh("settings put global development_settings_enabled $developer; settings put global adb_wifi_enabled $wireless")
        // SystemUI can revert the write while asking for network approval.
        var since = SystemClock.uptimeMillis()
        waitFor("developer options=$developerOptions, wireless debugging=$wirelessDebugging") {
            if (wirelessDebugging) allowDebuggingNetwork()
            val state = sh("settings get global development_settings_enabled; settings get global adb_wifi_enabled")
            val matches = state.trim() == "$developer\n$wireless"
            if (!matches) since = SystemClock.uptimeMillis()
            matches && (!wirelessDebugging || SystemClock.uptimeMillis() - since >= 2_000)
        }
    }

    private fun connectWifi() {
        fun connected() = "Wifi is connected to" in sh("cmd wifi status")
        if (connected()) return
        sh("svc wifi enable")
        waitFor("Wi-Fi enabled") { "Wifi is enabled" in sh("cmd wifi status") }
        if (connected()) return
        sh("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; am start -W -a android.settings.WIFI_SETTINGS")
        waitFor("AndroidWifi") {
            try {
                connected() || ui.findObject(By.text("AndroidWifi"))?.click() != null
            } catch (_: StaleObjectException) {
                false
            }
        }
        waitFor("Wi-Fi connection", check = ::connected)
        ui.pressHome()
    }

    private fun allowDebuggingNetwork() {
        try {
            val always = ui.findObject(By.res("android:id/alwaysUse")) ?: return
            if (!always.isChecked) always.click()
            ui.findObject(By.res("android:id/button1"))?.click()
        } catch (_: StaleObjectException) {
            // The dialog can disappear between lookups.
        }
    }

    fun granted(permission: String) = "$permission: granted=true" in sh("dumpsys package $PKG")

    fun listening() = ok("nc -w 1 127.0.0.1 $PORT </dev/null")

    /** What the app does to fetch the server's binder. */
    fun knock() {
        listening()
    }

    fun awaitClosed() = waitFor("the server to close") { !listening() }

    fun stopServers() {
        sh("pkill -f 'slipstream-serve[r]'")
        awaitClosed()
    }

    /** As ServerStarter does, with ShellServer.command's command line. */
    fun startServer(token: String?) {
        val path = apkPath()
        sh(
            "CLASSPATH='$path' setsid /system/bin/app_process /system/bin --nice-name=slipstream-server " +
                "$PKG.ShellServer '$path' ${token?.let { "'$it'" }.orEmpty()} </dev/null >/dev/null 2>&1 &",
        )
        waitFor("the server to listen", 5_000) { listening() }
    }

    /** Replaces one of the app's SharedPreferences files, the app stopped so it rereads it. */
    private fun writePrefs(name: String, entry: String) {
        sh("am force-stop $PKG")
        val xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    $entry\n</map>"
        sh("run-as $PKG sh -c 'mkdir -p shared_prefs && cat > shared_prefs/$name.xml' <<'EOF'\n$xml\nEOF")
    }

    /** As Server.token keeps it. */
    fun setToken(token: String) = writePrefs("server", "<string name=\"token\">$token</string>")

    /** As ServerStarter.setPaired keeps it. */
    fun setPaired() = writePrefs("adb", "<boolean name=\"paired\" value=\"true\" />")

    /** As BlockAndroidAutoSwitch keeps it; global only once there's a profile. */
    fun setBlockAndroidAuto() = writePrefs(
        "slipstream",
        "<string name=\"vehicles\">[{&quot;id&quot;:&quot;1&quot;,&quot;name&quot;:&quot;Profile 1&quot;}]</string>" +
            "<boolean name=\"block_android_auto\" value=\"true\" />",
    )

    /** A server started with this install's token, connected. */
    fun connectedServer() {
        val token = UUID.randomUUID().toString()
        stopServers()
        setToken(token)
        mark()
        startServer(token)
        awaitLog("Server connected")
    }

    fun openApp() {
        sh("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; am start -W -n $PKG/.PhoneRemoteActivity")
    }

    /** Every text showing, for failure messages. */
    private fun screen() = ui.findObjects(By.text(Pattern.compile(".+"))).mapNotNull {
        try {
            it.text
        } catch (_: StaleObjectException) {
            null
        }
    }

    private fun shows(text: String) = shows(By.textContains(text))

    /** Read afresh: the cached tree can miss a change. */
    fun shows(what: BySelector): Boolean {
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            automation.clearCache()
        } else {
            // Setting it clears the cache.
            automation.serviceInfo = automation.serviceInfo
        }
        return ui.hasObject(what)
    }

    private fun await(timeoutMs: Long, check: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (!check()) {
            if (SystemClock.uptimeMillis() > end) return false
            SystemClock.sleep(POLL_MS)
        }
        return true
    }

    fun awaitText(text: String, timeoutMs: Long = 20_000) =
        assertTrue("\"$text\" not on screen: ${screen()}", await(timeoutMs) { shows(text) })

    fun awaitGone(text: String, timeoutMs: Long = 20_000) =
        assertTrue("\"$text\" still on screen: ${screen()}", await(timeoutMs) { !shows(text) })

    fun assertNoText(text: String) = assertFalse("\"$text\" on screen: ${screen()}", shows(text))

    private const val POLL_MS = 500L

    /** [issue] shown, and none of the other server issues. */
    fun assertServerIssue(issue: String) {
        waitFor("only $issue among server issues") {
            shows(issue) && (SERVER_ISSUES - issue).none(::shows)
        }
    }
}
