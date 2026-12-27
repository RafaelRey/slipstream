package io.github.cfraz89.slipstream

import android.graphics.ImageFormat
import android.graphics.Rect
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.Prefs
import io.github.cfraz89.slipstream.launcher.SplitLayout
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.rules.ExternalResource
import java.util.concurrent.atomic.AtomicInteger

/**
 * Home on a display opened as a session opens it, from the shell server's display service in this
 * process: [DOCKED] beside notifications. Each test starts on home with nothing focused. Needs
 * freeform support.
 */
class HomeDisplay : ExternalResource() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val context get() = instrumentation.targetContext

    fun sh(script: String): String {
        val (out, input) = instrumentation.uiAutomation.executeShellCommandRw("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write("$script\n".toByteArray()) }
        return ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes().decodeToString() }
    }

    fun waitFor(what: String, timeoutMs: Long = 20_000, check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (!check()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError("Timed out waiting for $what\n${sh("am stack list")}")
            Thread.sleep(100)
        }
    }

    /** [pkg]'s visible task on the display, by its bounds. */
    fun bounds(pkg: String): Rect? {
        val display = Shell.displayId ?: return null
        var onDisplay = false
        for (line in sh("am stack list").lines()) {
            if (line.startsWith("RootTask")) onDisplay = "displayId=$display " in line
            if (!onDisplay || !line.contains(" $pkg/") || !line.contains("visible=true")) continue
            val (l, t, r, b) = BOUNDS.find(line)?.destructured ?: continue
            return Rect(l.toInt(), t.toInt(), r.toInt(), b.toInt())
        }
        return null
    }

    fun taskVisible(component: String) = sh("am stack list").lineSequence().any {
        it.contains("$component ") && "visible=true" in it
    }

    fun closeTasks(component: String) = waitFor("$component to close") {
        val tasks = sh("am stack list").lineSequence().filter { "$component " in it }
            .mapNotNull { TASK_ID.find(it)?.groupValues?.get(1) }.toList()
        tasks.forEach { sh("am stack remove $it") }
        tasks.isEmpty()
    }

    /** Android kills an app that's sent keys while it has no focused window. */
    fun awaitKeys(pkg: String) = waitFor("$pkg to take keys") { hasKeys(pkg) }

    fun hasKeys(pkg: String): Boolean {
        val focus = sh("dumpsys window displays").substringAfter("mDisplayId=${Shell.displayId} ", "")
            .lineSequence().firstOrNull { "mCurrentFocus=" in it }
        return focus != null && " $pkg/" in focus
    }

    fun awaitDocked(timeoutMs: Long = 20_000): Rect {
        var bounds: Rect? = null
        waitFor("$DOCKED in its dock", timeoutMs) { bounds(DOCKED)?.also { bounds = it }?.let(::inLeftPane) == true }
        return bounds!!
    }

    private fun inLeftPane(bounds: Rect) = !bounds.isEmpty && bounds.right <= WIDTH / 2 && bounds.width() < WIDTH / 2

    override fun before() {
        assumeTrue("no freeform support", DeviceDisplay.barsInDisplay(context))
        if (display == null) open()
        // The runner finishes each test's activities.
        waitFor("the last test's home to close") { !closing() }
        DeviceDisplay.goHome(context)
        HomeFocus.reset()
        waitFor("home") { !Shell.coversHome() && !HomeBars.drawerOpen && HomeBars.toggleDrawer != null }
    }

    private fun closing(): Boolean {
        var closing = false
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            closing = (Stage.entries - Stage.DESTROYED).flatMap(monitor::getActivitiesInStage).any { it.isFinishing }
        }
        return closing
    }

    /** Once per run, as a session does. */
    private fun open() {
        sh("am force-stop $DOCKED")
        startServer()

        Prefs.setSide(context, 0, DOCKED)
        Prefs.setSide(context, 1, Prefs.NOTIFICATIONS)
        Prefs.setSplitLayout(context, SplitLayout(stacked = false, share = 0.5f))
        show()
    }

    /** Unless this install's is running; an earlier install's is replaced. */
    fun startServer() {
        if (Server.get() != null) return
        sh("pkill -f 'slipstream-serve[r]'")
        sh(ShellServer.command(context.applicationInfo.sourceDir, Server.token(context)))
        waitFor("the server") { Server.get() != null }
    }

    /** Home on a new display, the last one closed. */
    fun replace() {
        val old = surface
        Shell.active!!.release()
        show()
        old?.close()
    }

    /** [block] while settings' preview has the display, then home again. */
    fun preview(block: () -> Unit) {
        val old = surface
        val reader = reader()
        val open = PreviewDisplay.worker.submit<PreviewDisplay.Open?> {
            PreviewDisplay.open(context, reader.surface, WIDTH, HEIGHT)
        }.get()
        assertNotNull("no preview", open)
        try {
            block()
        } finally {
            PreviewDisplay.worker.submit(open!!.close).get()
            show()
            reader.close()
            old?.close()
        }
    }

    /** PRIVATE takes whatever format the producer draws in. */
    private fun reader(width: Int = WIDTH, height: Int = HEIGHT) = ImageReader.newInstance(width, height, ImageFormat.PRIVATE, 2).apply {
        setOnImageAvailableListener({
            frames.incrementAndGet()
            it.acquireLatestImage()?.close()
        }, Handler(Looper.getMainLooper()))
    }

    /** [block] in a session on a [width] by [height] device, which resizes the kept display, then in the usual one. */
    fun onDevice(width: Int, height: Int, block: () -> Unit) {
        endSession()
        try {
            show(width, height)
            block()
        } finally {
            endSession()
            show()
        }
    }

    private fun endSession() {
        bars?.run()
        display?.run()
        surface?.close()
    }

    private fun show(width: Int = WIDTH, height: Int = HEIGHT) {
        val reader = reader(width, height)
        display = Shell.open(reader.surface, width, height, DENSITY, LAUNCHER)
        assertNotNull("no display", display)
        surface = reader
        bars = BarWindow.show(context, Navbar.layout(context, Rect(0, 0, width, height)))
    }

    companion object {
        const val WIDTH = 1280
        const val HEIGHT = 720
        const val DENSITY = 240
        /** The display has drawn. */
        val frames = AtomicInteger()
        const val DOCKED = "com.android.settings"
        const val LAUNCHER = "io.github.cfraz89.slipstream/io.github.cfraz89.slipstream.launcher.HomeActivity"
        val TASK_ID = Regex("""taskId=(\d+)""")
        val BOUNDS = Regex("""bounds=\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")
        private var display: Runnable? = null
        private var bars: Runnable? = null
        private var surface: ImageReader? = null
    }
}
