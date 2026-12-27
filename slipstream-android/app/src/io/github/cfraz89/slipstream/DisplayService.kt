package io.github.cfraz89.slipstream

import android.app.AppOpsManager
import android.app.WallpaperManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Point
import android.graphics.Rect
import io.github.cfraz89.slipstream.aa.AndroidAuto
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Display
import io.github.cfraz89.slipstream.hidden.ActivityManager
import io.github.cfraz89.slipstream.hidden.ActivityTaskManager
import io.github.cfraz89.slipstream.hidden.ActivityThread
import io.github.cfraz89.slipstream.hidden.Hidden
import io.github.cfraz89.slipstream.hidden.HiddenBluetoothDevice
import io.github.cfraz89.slipstream.hidden.HiddenInputEvent
import io.github.cfraz89.slipstream.hidden.HiddenWallpaperManager
import io.github.cfraz89.slipstream.hidden.IActivityTaskManager
import io.github.cfraz89.slipstream.hidden.IWifiManager
import io.github.cfraz89.slipstream.hidden.IWindowManager
import io.github.cfraz89.slipstream.hidden.InputManagerGlobal
import io.github.cfraz89.slipstream.hidden.RootTaskInfo
import io.github.cfraz89.slipstream.hidden.WindowContainerTransaction
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SystemClock
import android.system.Os
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Surface
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Run as shell by [ShellServer]: creates the trusted display and injects input. */
class DisplayService(private val context: Context?) : IDisplayService.Stub() {

    private companion object {
        const val TAG = "slipstream"
        const val SHELL = "com.android.shell"
        const val LAUNCHER_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED

        // PUBLIC so the IME can show. No system decorations: the launcher has its own taskbar.
        const val FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            (1 shl 6) or // SUPPORTS_TOUCH
            (1 shl 8) or // DESTROY_CONTENT_ON_REMOVAL
            (1 shl 10) or // TRUSTED
            (1 shl 14) // OWN_FOCUS

        private const val SYSTEM_LOG_NAME = "slipstream-system.log"
        /** Out of the user's sight; reports read it through [systemLog]. */
        const val SYSTEM_LOG = "/data/local/tmp/$SYSTEM_LOG_NAME"
        private const val OLD_SYSTEM_LOG = "/sdcard/Download/$SYSTEM_LOG_NAME"
        val SYSTEM_LOG_SUFFIXES = listOf("", ".1", ".2", ".3")
        const val UPDATE_APK = "/data/local/tmp/slipstream-update.apk"

        /** Logged at info; everything else at warning. */
        val SYSTEM_LOG_TAGS = listOf(
            "slipstream", "AndroidRuntime", "ActivityManager", "ActivityTaskManager", "WindowManager",
            "PowerManagerService", "DisplayManagerService", "DisplayDeviceRepository",
            "KeyguardViewMediator", "WifiClientModeImpl", "WifiNetworkFactory",
            "WifiConnectivityManager", "WifiNative", "ConnectivityService", "BluetoothAdapter",
            "BluetoothManagerService", "AdapterService", "UserServiceManager", "MediaCodec",
            "CCodec",
            // DMD2 rescaling between displays.
            "DisplayMetricsGuard", "DisplayUtils",
        )

        /** ViewConfiguration's, which apps time long presses by. */
        const val REPEAT_TIMEOUT_MS = 400L
        const val REPEAT_DELAY_MS = 50L

        const val PRIMARY_JOIN_MS = 30_000L
        const val PRIMARY_RETRY_MS = 8_000L
        /** Above the 50 where Android counts a network bad and looks elsewhere. */
        const val CONNECTED_SCORE = 60
        const val PRIMARY_POLL_MS = 500L
        const val WIFI_ON_MS = 5_000L
        const val ASSISTANT_WAIT_MS = 3_000L
        const val FIT_MS = 250L
        /** So an app that won't stay open isn't started over and over. */
        const val REOPEN_MS = 5_000L
        const val IMMERSIVE_MS = 1_000L
        /** "Window{hash u0 pkg/activity}". */
        val WINDOW_PACKAGE = Regex("""Window\{\w+ u\d+ ([\w.]+)/""")
        const val ACTIVITY_TYPE_STANDARD = 1
        const val WINDOWING_MODE_FULLSCREEN = 1
        const val WINDOWING_MODE_FREEFORM = 5
        const val DEVICE_DROP_MS = 10_000L
        /** Lets the device reconnect first, as it would on its own. */
        const val DEVICE_SETTLE_MS = 2_000L
        const val OP_LINGER_MS = 60_000L
        const val OP_RESTORE_MS = 250L
        const val BLOCKED_OP = "BLUETOOTH_CONNECT"
        val MAC = Regex("MAC: ([0-9a-fA-F:]{17})")

        /** The IME defaults to the phone's display. Needs INTERNAL_SYSTEM_WINDOW and a trusted display. */
        fun keyboardHere(displayId: Int) {
            try {
                Hidden.service<IWindowManager>("window", "android.view.IWindowManager")
                    .setDisplayImePolicy(displayId, 0 /* DISPLAY_IME_POLICY_LOCAL */)
            } catch (e: RuntimeException) {
                Log.w(TAG, "The keyboard stays on the phone", e)
            }
        }

        private val injector by lazy { InputManagerGlobal.getInstance() }

        /** The last event was refused although [mayInject]. */
        @Volatile private var refusedRegardless = false

        fun inject(event: InputEvent, displayId: Int) {
            Hidden.wrap<HiddenInputEvent>(event).setDisplayId(displayId)
            try {
                injector.injectInputEvent(event, 0 /* INJECT_INPUT_EVENT_MODE_ASYNC */)
                refusedRegardless = false
            } catch (e: SecurityException) {
                refusedRegardless = mayInject()
                throw e
            }
        }

        /** HyperOS and MIUI deny the shell this until Developer options' "USB debugging (Security settings)" is on. */
        private fun mayInject() = shellHas("android.permission.INJECT_EVENTS")

        private fun shellHas(permission: String) = ActivityManager.getService()
            .checkPermission(permission, Os.getpid(), Os.getuid()) == PackageManager.PERMISSION_GRANTED

        fun injectionBlocked() = refusedRegardless || !mayInject()

        fun run(vararg command: String): String {
            try {
                val process = ProcessBuilder(*command).redirectErrorStream(true).start()
                val out = String(process.inputStream.readBytes())
                process.waitFor()
                return out
            } catch (e: IOException) {
                // Arguments may hold a WiFi password.
                Log.w(TAG, "Could not run ${command[0]}", e)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            return ""
        }
    }

    private var display: VirtualDisplay? = null
    private var closeDevice: (() -> Unit)? = null
    /** Width, height, density. */
    private var size = Triple(0, 0, 0)
    private var awake: StayAwake? = null
    private var fingers = Fingers()
    private var systemLog: Process? = null
    /** Files of this size, or no log while zero; set by the app on connecting. */
    private var systemLogKb = 0

    init {
        SYSTEM_LOG_SUFFIXES.forEach { File(OLD_SYSTEM_LOG + it).delete() }
    }

    private val displayId get() = display?.display?.displayId

    override fun captureAudio(sampleRate: Int, channels: Int): ParcelFileDescriptor? =
        context?.let { ShellAudio.capture(it, sampleRate, channels) }

    override fun systemLog(part: Int): ParcelFileDescriptor? {
        val suffix = SYSTEM_LOG_SUFFIXES.getOrNull(part) ?: return null
        return try {
            ParcelFileDescriptor.open(File(SYSTEM_LOG + suffix), ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (e: FileNotFoundException) {
            null
        }
    }

    /** Detached: replacing the app ends this service with it. */
    override fun install(apk: ParcelFileDescriptor, reopen: String): Boolean {
        val file = File(UPDATE_APK)
        return try {
            ParcelFileDescriptor.AutoCloseInputStream(apk).use { input -> file.outputStream().use { input.copyTo(it) } }
            ProcessBuilder(
                "setsid", "sh", "-c",
                "pm install -r $UPDATE_APK; rm -f $UPDATE_APK; am start -n $reopen",
            ).redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
            true
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't start the install", e)
            file.delete()
            false
        }
    }

    @Synchronized
    override fun setSystemLog(on: Boolean, fileKb: Int) {
        systemLogKb = if (on) fileKb else 0
        startSystemLog()
    }

    @Synchronized
    override fun clearSystemLog() {
        stopSystemLog()
        SYSTEM_LOG_SUFFIXES.forEach { File(SYSTEM_LOG + it).delete() }
        startSystemLog()
    }

    override fun systemLogSize(): Long = SYSTEM_LOG_SUFFIXES.sumOf { File(SYSTEM_LOG + it).length() }

    private fun stopSystemLog() {
        systemLog?.destroy()
        systemLog = null
        // A previous service's logcat outlives it; two writers would rotate over each other.
        run("pkill", "-f", SYSTEM_LOG_NAME)
    }

    /** System logs the app can't read itself, in [SYSTEM_LOG_SUFFIXES]' files of [systemLogKb]. */
    private fun startSystemLog() {
        stopSystemLog()
        if (systemLogKb <= 0) return
        try {
            val command = listOf(
                "logcat", "-b", "main,system,crash", "-v", "time", "-T", "1",
                "-f", SYSTEM_LOG, "-r", systemLogKb.toString(), "-n", (SYSTEM_LOG_SUFFIXES.size - 1).toString(), "*:W",
            ) + SYSTEM_LOG_TAGS.map { "$it:I" }
            systemLog = ProcessBuilder(command).start()
        } catch (e: IOException) {
            Log.w(TAG, "No system log", e)
        }
    }

    /** The display service checks the caller's package against its uid. */
    private fun shellContext(): Context = object : ContextWrapper(context) {
        override fun getPackageName() = SHELL

        override fun getOpPackageName() = SHELL
    }

    @Synchronized
    override fun create(surface: Surface, width: Int, height: Int, density: Int): Int {
        release()
        return try {
            // A VirtualDevice display stays awake and unlocked with the phone's screen off.
            val device = VirtualDevices(shellContext()).create("slipstream", width, height, density, surface, FLAGS)
            closeDevice = device?.close
            val created = device?.display ?: Hidden.new(DisplayManager::class.java, shellContext())
                .createVirtualDisplay("slipstream", width, height, density, surface, FLAGS)
            Log.i(TAG, if (device != null) "Display from a VirtualDevice" else "Display in the phone's display group")
            display = created
            size = Triple(width, height, density)
            fingers = Fingers()
            val id = created.display.displayId
            Log.i(TAG, "Display $id at ${width}x$height, ${density}dpi")
            awake = StayAwake(shellContext()).also { it.start() }
            keyboardHere(id)
            id
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not create a display", e)
            -1
        }
    }

    @Synchronized
    override fun resume(surface: Surface, width: Int, height: Int, density: Int): Int {
        val d = display ?: return -1
        return try {
            if (size != Triple(width, height, density)) {
                d.resize(width, height, density)
                size = Triple(width, height, density)
            }
            d.surface = surface
            fingers = Fingers()
            awake = StayAwake(shellContext()).also { it.start() }
            Log.i(TAG, "Display ${d.display.displayId} resumed at ${width}x$height, ${density}dpi")
            d.display.displayId
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not resume the display", e)
            release()
            -1
        }
    }

    /** Kept for the next session. */
    @Synchronized
    override fun detach() {
        val d = display ?: return
        d.surface = null
        awake?.stop()
        awake = null
        Log.i(TAG, "Display ${d.display.displayId} detached, kept for the next session")
    }

    @Synchronized
    override fun touch(action: Int, pointer: Int, x: Float, y: Float) {
        val id = displayId ?: return
        val event = fingers.event(action, pointer, x, y) ?: return
        try {
            inject(event, id)
        } catch (e: RuntimeException) {
            stats.refused()
            Log.w(TAG, "Could not inject a touch", e)
        } finally {
            event.recycle()
        }
    }

    private val stats = ServerStats()

    override fun workload(): String =
        "${stats.take()}, display in ${if (closeDevice != null) "its own" else "the phone's"} group"

    override fun allowNotificationListener(component: String) {
        run("cmd", "notification", "allow_listener", component)
    }

    /** Down times by key, so a release spans its press. */
    private val downAt = HashMap<Int, Long>()

    /** Injected keys get no repeats from the system, so apps never see a long press without these. */
    private val repeater = Executors.newSingleThreadScheduledExecutor()
    private val repeats = HashMap<Int, ScheduledFuture<*>>()

    /** As the virtual keyboard, which Android labels every injected key with. */
    private fun injectKey(id: Int, code: Int, down: Boolean, meta: Int) {
        repeats.remove(code)?.cancel(false)
        val now = SystemClock.uptimeMillis()
        val pressed = if (down) now.also { downAt[code] = it } else downAt.remove(code) ?: now
        val sent = injectKeyEvent(id, keyEvent(pressed, now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0, meta, 0))
        if (!sent || !down) return
        var count = 0
        repeats[code] = repeater.scheduleWithFixedDelay({
            synchronized(this) {
                // The display closed under the press.
                if (displayId != id || downAt[code] != pressed) {
                    repeats.remove(code)?.cancel(false)
                    return@synchronized
                }
                count++
                val flags = if (count == 1) KeyEvent.FLAG_LONG_PRESS else 0
                injectKeyEvent(id, keyEvent(pressed, SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, code, count, meta, flags))
            }
        }, REPEAT_TIMEOUT_MS, REPEAT_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun keyEvent(pressed: Long, at: Long, action: Int, code: Int, repeat: Int, meta: Int, flags: Int) = KeyEvent(
        pressed, at, action, code, repeat, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD,
    )

    private fun injectKeyEvent(id: Int, event: KeyEvent): Boolean = try {
        inject(event, id)
        true
    } catch (e: RuntimeException) {
        Log.w(TAG, "Key ${event.keyCode} lost", e)
        false
    }

    @Synchronized
    override fun key(code: Int, down: Boolean, meta: Int) {
        val id = displayId ?: return
        injectKey(id, code, down, meta)
    }

    @Synchronized
    override fun launch(component: String) = start(component)

    override fun launchExitingOnBack(component: String) =
        start(component, "--ez", "io.github.cfraz89.slipstream.EXIT_ON_BACK", "true")

    @Volatile private var appBounds: Rect? = null
    @Volatile private var home: String? = null
    /** Packages over home, in order, and where. */
    @Volatile private var docks: Map<String, Rect> = emptyMap()
    /** Of [docks], those switched to; see [Docking.undocked]. */
    @Volatile private var undocked: Map<String, Long> = emptyMap()
    private var fitting: ScheduledFuture<*>? = null
    /** Where apps hiding the system bars go, short of the navbar's grip; null keeps them in [appBounds]. */
    @Volatile private var immersiveBounds: Rect? = null
    /** Packages whose windows hide the system bars, so are kept clear of ours. */
    @Volatile private var immersive: Set<String> = emptySet()
    private var immersiveAt = 0L
    /** When each app was last launched here. */
    private val launched = ConcurrentHashMap<String, Long>()
    /** Tasks last made focusable or not. On [repeater]. */
    private val focusable = HashMap<Int, Boolean>()
    /** By task, while it isn't in its bounds. On [repeater]. */
    private val placing = HashMap<Int, Attempts<Rect>>()
    /** As [keysTo] gives it. */
    @Volatile private var keyApp: String? = null

    /** Freeform lets tasks take bounds short of the display. */
    @Synchronized
    override fun setBounds(apps: IntArray, home: String, docks: IntArray, docked: Array<String>, immersive: IntArray) {
        val id = displayId ?: return
        fun IntArray.rect(at: Int = 0) = if (size >= at + 4) Rect(this[at], this[at + 1], this[at + 2], this[at + 3]) else null
        immersiveBounds = immersive.rect()
        val bounds = apps.rect()
        appBounds = bounds
        this.home = home
        val dropped = this.docks.keys - docked.toSet()
        this.docks = docked.withIndex().mapNotNull { (i, app) -> docks.rect(i * 4)?.let { app to it } }.toMap()
        if (dropped.isNotEmpty()) repeater.execute { sendBack(id, dropped) }
        run("cmd", "window", "set-display-windowing-mode", "-d", id.toString(), if (bounds == null) "1" else "5")
        fitting?.cancel(false)
        fitting = bounds?.let { repeater.scheduleWithFixedDelay(::fitTasks, 0, FIT_MS, TimeUnit.MILLISECONDS) }
        openDocked()
    }

    /** Behind home, as if minimised: [apps] left the dashboard. */
    private fun sendBack(id: Int, apps: Set<String>) {
        try {
            val atm = ActivityTaskManager.getService()
            val wct = WindowContainerTransaction.new()
            var any = false
            for (task in atm.getAllRootTaskInfosOnDisplay(id)) {
                if (task.baseActivity?.packageName !in apps || task.baseActivity?.flattenToString() == home) continue
                wct.reorder(task.token, false)
                any = true
            }
            if (any) atm.getWindowOrganizerController().applyTransaction(wct)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't send $apps back on display $id", e)
        }
    }

    /** Over home, each in its dock; the first ends up on top. */
    private fun openDocked() {
        undocked = emptyMap()
        docks.keys.reversed().forEach(::open)
    }

    /** Tasks open at the default freeform size, including ones apps open. */
    private fun fitTasks() {
        val id = displayId ?: return
        val bounds = appBounds ?: return
        val mode = display?.display?.mode ?: return
        val whole = Rect(0, 0, mode.physicalWidth, mode.physicalHeight)
        val from = SystemClock.uptimeMillis()
        try {
            val atm = ActivityTaskManager.getService()
            val tasks = atm.getAllRootTaskInfosOnDisplay(id)
            val top = tasks.firstOrNull { it.isVisible }
            val running = tasks.mapNotNull { it.baseActivity?.packageName }.toSet()
            refreshImmersive(top, running)
            undocked = Docking.undocked(undocked, running, SystemClock.uptimeMillis(), REOPEN_MS)
            val ids = tasks.map { it.taskId }.toSet()
            focusable.keys.retainAll(ids)
            placing.keys.retainAll(ids)
            val keys = keyApp
            for (task in tasks) {
                if (task.topActivityType != ACTIVITY_TYPE_STANDARD) continue
                val isHome = task.baseActivity?.flattenToString() == home
                val pkg = task.baseActivity?.packageName
                // One filling the apps' bounds is placed as if fullscreen.
                val dock = docks[pkg]?.takeIf { Docking.docked(pkg, docks.keys, undocked) && it != bounds }
                // Freeform windows get no navigation bar insets, so apps end at the navbar.
                val target = when {
                    isHome -> whole
                    dock != null -> dock
                    pkg in immersive -> immersiveBounds ?: bounds
                    else -> bounds
                }
                val fullscreen = !isHome && task.getWindowingMode() == WINDOWING_MODE_FULLSCREEN
                if (!fullscreen && task.bounds == target) {
                    placing.remove(task.taskId)
                } else {
                    Attempts.next(placing[task.taskId], target, from)?.let {
                        placing[task.taskId] = it
                        val was = if (fullscreen) "fullscreen" else task.bounds.toShortString()
                        stats.resized("$pkg from $was to ${target.toShortString()}")
                        if (fullscreen) float(atm, task, target) else atm.resizeTask(task.taskId, target, 0 /* RESIZE_MODE_SYSTEM */)
                    }
                }
                // Under an app, a tap on home's bars mustn't raise it or take the app's keys.
                Docking.focusable(isHome, task.taskId == top?.taskId, pkg, dock != null, task.taskId in focusable, keys, APP_ID)
                    ?.let { focus(atm, task, it) }
            }
            val visible = tasks.mapNotNull { if (it.isVisible) it.baseActivity?.packageName else null }.toSet()
            reopenClosed(visible, top)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't fit tasks on display $id", e)
        } finally {
            stats.fitted(SystemClock.uptimeMillis() - from)
        }
    }

    /** An app's new task can open fullscreen, which ignores resizing. */
    private fun float(atm: IActivityTaskManager, task: RootTaskInfo, bounds: Rect) {
        val wct = WindowContainerTransaction.new()
        wct.setWindowingMode(task.token, WINDOWING_MODE_FREEFORM)
        wct.setBounds(task.token, bounds)
        atm.getWindowOrganizerController().applyTransaction(wct)
    }

    /** A docked app closed (by back, say) opens again in its dock, while home shows. */
    private fun reopenClosed(visible: Set<String>, top: RootTaskInfo?) {
        val homeShows = top?.baseActivity?.flattenToString() == home ||
            Docking.docked(top?.baseActivity?.packageName, docks.keys, undocked)
        val now = SystemClock.uptimeMillis()
        Docking.toReopen(docks.keys.toList(), undocked, visible, homeShows, launched, now, REOPEN_MS).forEach { app ->
            open(app)
            launched[app] = now
        }
    }

    /** For [top]'s apps, at most every [IMMERSIVE_MS]; the others [running] stay as last seen. */
    private fun refreshImmersive(top: RootTaskInfo?, running: Set<String>) {
        if (immersiveBounds == null) {
            immersive = emptySet()
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - immersiveAt < IMMERSIVE_MS) return
        immersiveAt = now
        val apps = setOfNotNull(top?.baseActivity?.packageName, top?.topActivity?.packageName) - APP_ID
        immersive = (immersive intersect running) - apps + apps.filter(::hidesBars)
    }

    /** From its windows' requested bar visibility. A dump holds the window manager's lock, so only [app]'s. */
    private fun hidesBars(app: String): Boolean {
        var its = false
        for (line in run("dumpsys", "window", app).lineSequence()) {
            val t = line.trim()
            if (t.startsWith("Window #")) {
                its = WINDOW_PACKAGE.find(t)?.groupValues?.get(1) == app
            } else if (its && t.startsWith("Requested non-default-visibility types:") && "navigationBars" in t) {
                return true
            }
        }
        return false
    }

    override fun immersiveApps(): Array<String> = immersive.toTypedArray()

    private fun focus(atm: IActivityTaskManager, task: RootTaskInfo, focusable: Boolean) {
        if (this.focusable[task.taskId] == focusable) return
        val wct = WindowContainerTransaction.new()
        wct.setFocusable(task.token, focusable)
        atm.getWindowOrganizerController().applyTransaction(wct)
        this.focusable[task.taskId] = focusable
    }

    override fun keysTo(app: String?) {
        keyApp = app
        repeater.execute(::fitTasks)
    }

    override fun recentApps(): Array<String> {
        val id = displayId ?: return emptyArray()
        return try {
            ActivityTaskManager.getService().getAllRootTaskInfosOnDisplay(id)
                .filter { it.topActivityType == ACTIVITY_TYPE_STANDARD }
                .mapNotNull { it.baseActivity?.packageName }
                .filter { it != APP_ID }.distinct().toTypedArray()
        } catch (e: RuntimeException) {
            Log.w(TAG, "No tasks for display $id", e)
            emptyArray()
        }
    }

    private fun start(component: String, vararg extras: String) {
        val id = displayId ?: return
        val target = resolve(component) ?: return
        // An existing task on the phone would take the launch there.
        ComponentName.unflattenFromString(target)?.let { moveOver(it.packageName, id) }
        if (target == home && extras.isEmpty() && raiseHome(id)) {
            // Docked apps not yet running.
            undocked = emptyMap()
            docks.keys.reversed().filter { dockTask(id, it) == null }.forEach(::open)
        } else {
            val out = run("am", "start", "--display", id.toString(), "-n", target, *extras)
            if ("Error" in out || "Warning" in out) Log.w(TAG, "Launching $target: ${out.trim()}")
            if (target == home && extras.isEmpty()) openDocked()
        }
        // Home on top takes focus without waiting for the next fit.
        if (appBounds != null) repeater.execute(::fitTasks)
    }

    /** "pkg/class", resolving a bare package to its first launcher activity; null if it has none. */
    private fun resolve(component: String): String? {
        if ("/" in component) return component
        // Several launcher activities pick the first, as a launch intent does.
        val found = run(
            "cmd", "package", "query-activities", "--brief", "-a", "android.intent.action.MAIN",
            "-c", "android.intent.category.LAUNCHER", component,
        )
        return found.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("$component/") }
            ?: null.also { Log.w(TAG, "No launcher activity in ${found.trim()}") }
    }

    /** Moves [app]'s full-screen tasks from the phone to the display. */
    private fun moveOver(app: String, id: Int) {
        // Slipstream's own screens belong on the phone.
        if (app == APP_ID) return
        try {
            val atm = ActivityTaskManager.getService()
            for (task in atm.getAllRootTaskInfosOnDisplay(Display.DEFAULT_DISPLAY)) {
                // WINDOWING_MODE_UNDEFINED or FULLSCREEN.
                if (task.baseActivity?.packageName != app || task.getWindowingMode() > 1) continue
                if (task.topActivityType != ACTIVITY_TYPE_STANDARD) continue
                atm.moveRootTaskToDisplay(task.taskId, id)
                Log.i(TAG, "Moved $app over from the phone")
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't move $app over", e)
        }
    }

    /** As the app icon does: an open task comes to the front as it was. */
    override fun launchOnPhone(component: String) {
        run(
            "am", "start", "--display", "0", "-a", Intent.ACTION_MAIN, "-c", Intent.CATEGORY_LAUNCHER,
            "-f", LAUNCHER_FLAGS.toString(), "-n", component,
        )
    }

    /** The assistant opens on the phone; its activity is unexported, so it's moved over once up. */
    override fun voice() {
        val id = displayId ?: return
        val assistant = ComponentName.unflattenFromString(run("settings", "get", "secure", "assistant").trim())
            ?.packageName ?: return
        run("input", "-d", "0", "keyevent", "KEYCODE_ASSIST")
        Thread {
            val deadline = SystemClock.elapsedRealtime() + ASSISTANT_WAIT_MS
            while (SystemClock.elapsedRealtime() < deadline) {
                if (moveTopOver(assistant, id)) return@Thread
                SystemClock.sleep(100)
            }
            Log.w(TAG, "The assistant didn't open on the phone")
        }.start()
    }

    /** Moves the phone's top task over if [app] owns it. */
    @Synchronized
    private fun moveTopOver(app: String, id: Int): Boolean = try {
        val atm = ActivityTaskManager.getService()
        val top = atm.getAllRootTaskInfosOnDisplay(Display.DEFAULT_DISPLAY).firstOrNull()
        if (top != null && top.topActivity?.packageName == app) {
            atm.moveRootTaskToDisplay(top.taskId, id)
            Log.i(TAG, "Moved the assistant over from the phone")
            true
        } else {
            false
        }
    } catch (e: RuntimeException) {
        Log.w(TAG, "Couldn't move the assistant over", e)
        true
    }

    override fun coversHome(): Boolean {
        val id = displayId ?: return false
        return try {
            val top = ActivityTaskManager.getService().getAllRootTaskInfosOnDisplay(id)
                .firstOrNull { it.isVisible && it.topActivityType == ACTIVITY_TYPE_STANDARD } ?: return false
            Docking.coversHome(top.baseActivity?.packageName, docks.keys, undocked, APP_ID)
        } catch (e: RuntimeException) {
            Log.w(TAG, "No top app for display $id", e)
            false
        }
    }

    override fun topPackage(): String? {
        val id = displayId ?: return null
        return try {
            ActivityTaskManager.getService().getAllRootTaskInfosOnDisplay(id)
                .filter { it.isVisible }
                .firstNotNullOfOrNull { it.topActivity?.packageName }
        } catch (e: RuntimeException) {
            Log.w(TAG, "No top app for display $id", e)
            null
        }
    }

    /** Moves the app's tasks over first, or the launch would resume it on the phone. */
    @Synchronized
    override fun bringOver(component: String) {
        val app = ComponentName.unflattenFromString(component)?.packageName ?: return
        // Switched to, a docked app joins the others.
        if (app in docks) undocked = undocked + (app to SystemClock.uptimeMillis())
        open(component)
        repeater.execute(::fitTasks)
    }

    private fun task(id: Int, match: (RootTaskInfo) -> Boolean): RootTaskInfo? = try {
        ActivityTaskManager.getService().getAllRootTaskInfosOnDisplay(id).firstOrNull(match)
    } catch (e: RuntimeException) {
        Log.w(TAG, "No tasks on display $id", e)
        null
    }

    /** Whether [tasks] came to the top, the last uppermost, in one transaction. */
    private fun raise(vararg tasks: RootTaskInfo): Boolean = try {
        ActivityTaskManager.getService().getWindowOrganizerController()
            .applyTransaction(WindowContainerTransaction.new().apply { tasks.forEach { reorder(it.token, true) } })
        true
    } catch (e: RuntimeException) {
        Log.w(TAG, "Couldn't raise ${tasks.map { it.baseActivity }}", e)
        false
    }

    /** Home with the running docked apps over it, raised in one transaction. */
    private fun raiseHome(id: Int): Boolean {
        val homeTask = task(id) { it.baseActivity?.flattenToString() == home } ?: return false
        val docked = docks.keys.reversed().mapNotNull { dockTask(id, it) }
        return raise(homeTask, *docked.toTypedArray())
    }

    private fun dockTask(id: Int, dock: String): RootTaskInfo? {
        val app = resolve(dock)?.let(ComponentName::unflattenFromString)?.packageName ?: return null
        return task(id) { it.baseActivity?.packageName == app && it.baseActivity?.flattenToString() != home }
    }

    /** Raises the app's task here if it has one: a VirtualDevice display refuses relaunching it in freeform. */
    private fun open(component: String) {
        val id = displayId ?: return
        val target = resolve(component) ?: return
        val app = ComponentName.unflattenFromString(target)?.packageName ?: return
        moveOver(app, id)
        val task = task(id) { it.baseActivity?.packageName == app && it.baseActivity?.flattenToString() != home }
        val now = SystemClock.uptimeMillis()
        when (Docking.open(task != null, launched[app], now, REOPEN_MS)) {
            Docking.Open.STARTING -> return
            Docking.Open.RAISE -> if (task != null && raise(task)) return
            Docking.Open.LAUNCH -> {}
        }
        launched[app] = now
        // NEW_TASK | RESET_TASK_IF_NEEDED, as a launcher does; the display's mode also exits PiP.
        val mode = if (appBounds == null) "1" else "5"
        run(
            "am", "start", "--display", id.toString(), "--windowingMode", mode, "-f", "0x10200000",
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-n", target,
        )
    }

    /** Drops [address]'s link and reconnects it, which restarts the device's iAP offers. Blocks. */
    override fun reconnectDevice(address: String): Boolean {
        fun fail(why: String, e: Exception? = null): Boolean {
            Log.w(TAG, "Couldn't reconnect $address: $why", e)
            return false
        }
        val adapter = try {
            shellAdapter()
        } catch (e: Exception) {
            return fail("no adapter", e)
        } ?: return fail("no adapter")
        val device = Hidden.wrap<HiddenBluetoothDevice>(adapter.getRemoteDevice(address))
        try {
            if (device.disconnect() != BluetoothStatusCodes.SUCCESS) return fail("disconnect refused")
            val dropped = SystemClock.uptimeMillis() + DEVICE_DROP_MS
            while (device.isConnected()) {
                if (SystemClock.uptimeMillis() > dropped) return fail("link didn't drop")
                Thread.sleep(PRIMARY_POLL_MS)
            }
            Log.i(TAG, "Dropped $address's link")
            Thread.sleep(DEVICE_SETTLE_MS)
            if (device.isConnected()) {
                Log.i(TAG, "$address reconnected itself")
            } else if (device.connect() != BluetoothStatusCodes.SUCCESS) {
                return fail("connect refused")
            }
            return true
        } catch (e: RuntimeException) {
            return fail("refused", e)
        } catch (e: InterruptedException) {
            return false
        }
    }

    /** Bluetooth's service lookup is only set up in app processes. */
    private val mainlineModules by lazy {
        try {
            ActivityThread.initializeMainlineModules()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't set up mainline modules", e)
        }
    }

    /** As the shell, which Bluetooth checks the caller's uid against. */
    private fun shellAdapter(): BluetoothAdapter? {
        mainlineModules
        val shell = AttributionSource.Builder(android.os.Process.myUid()).setPackageName(SHELL).build()
        val ctx = object : ContextWrapper(context) {
            override fun getAttributionSource() = shell

            // BluetoothManager takes its attribution from this.
            override fun createDeviceContext(deviceId: Int): Context = this
        }
        return Hidden.new(BluetoothManager::class.java, ctx).adapter
    }

    /** Android resets a runtime permission's op as it syncs permissions, mostly after a boot or an install. */
    private inner class BlockHold(val how: AndroidAutoBlock) : AppOpsManager.OnOpChangedListener {
        override fun onOpChanged(op: String?, packageName: String?) {
            repeater.schedule({ restore(this) }, OP_RESTORE_MS, TimeUnit.MILLISECONDS)
        }
    }

    private val blockLock = Any()
    private var blockHold: BlockHold? = null
    /** Refused although the shell has the permission. */
    private var refusedBlocks = emptySet<AndroidAutoBlock>()
    private val appOps by lazy { context?.getSystemService(AppOpsManager::class.java) }

    override fun androidAutoBlock(): String = synchronized(blockLock) {
        fun may(how: AndroidAutoBlock, permission: String) = how !in refusedBlocks && shellHas(permission)
        AndroidAutoBlock.of(
            maySetOps = may(AndroidAutoBlock.BLUETOOTH, "android.permission.MANAGE_APP_OPS_MODES"),
            mayDisable = may(AndroidAutoBlock.DISABLE, "android.permission.CHANGE_COMPONENT_ENABLED_STATE"),
        ).name
    }

    private fun hold(next: BlockHold?) {
        blockHold?.let { appOps?.stopWatchingMode(it) }
        blockHold = next
        if (next?.how == AndroidAutoBlock.BLUETOOTH) {
            appOps?.startWatchingMode("android:${BLOCKED_OP.lowercase()}", AndroidAuto.PACKAGE, next)
        }
    }

    private fun restore(hold: BlockHold) = synchronized(blockLock) {
        if (blockHold !== hold) return
        val op = run("appops", "get", "--user", "current", "--uid", AndroidAuto.PACKAGE, BLOCKED_OP)
        if ("ignore" !in op.lineSequence().first()) setBlocked(hold.how, true)
    }

    override fun blockAndroidAuto(how: String, holder: IBinder): Boolean = synchronized(blockLock) {
        val block = AndroidAutoBlock.valueOf(how)
        if (!setBlocked(block, true)) {
            refusedBlocks += block
            return false
        }
        val hold = BlockHold(block)
        hold(hold)
        // Late enough for a restarted app to hold it again first.
        val died = IBinder.DeathRecipient { repeater.schedule({ letGo(hold) }, OP_LINGER_MS, TimeUnit.MILLISECONDS) }
        try {
            holder.linkToDeath(died, 0)
        } catch (e: RemoteException) {
            died.binderDied()
        }
        true
    }

    override fun unblockAndroidAuto(how: String): Boolean = synchronized(blockLock) {
        val block = AndroidAutoBlock.valueOf(how)
        val done = setBlocked(block, false)
        if (done && blockHold?.how == block) hold(null)
        done
    }

    private fun letGo(hold: BlockHold) = synchronized(blockLock) {
        if (blockHold === hold) unblockAndroidAuto(hold.how.name)
    }

    private fun setBlocked(how: AndroidAutoBlock, blocked: Boolean): Boolean = when (how) {
        AndroidAutoBlock.BLUETOOTH -> setAppOp(AndroidAuto.PACKAGE, BLOCKED_OP, !blocked)
        AndroidAutoBlock.DISABLE -> setDisabled(AndroidAuto.PACKAGE, blocked)
        AndroidAutoBlock.REFUSED -> false
    }

    private fun setDisabled(pkg: String, disabled: Boolean): Boolean {
        val out = run("pm", if (disabled) "disable-user" else "default-state", "--user", "current", pkg).trim()
        val set = "new state" in out
        if (set) Log.i(TAG, out) else Log.e(TAG, "Couldn't ${if (disabled) "disable" else "enable"} $pkg: $out")
        return set
    }

    override fun setAppOp(pkg: String, op: String, allowed: Boolean): Boolean {
        val mode = if (allowed) "allow" else "ignore"
        // Runtime permissions' ops are checked by uid.
        val out = run("appops", "set", "--user", "current", "--uid", pkg, op, mode).trim()
        // Op missing on this build; nothing to set.
        if ("Unknown operation string" in out) {
            Log.i(TAG, "No $op on this build")
            return true
        }
        if (out.isNotEmpty()) {
            Log.e(TAG, "Couldn't set $pkg's $op to $mode: $out")
            return false
        }
        Log.i(TAG, "Set $pkg's $op to $mode")
        return true
    }

    override fun forceStop(pkg: String) {
        val out = run("am", "force-stop", pkg).trim()
        if (out.isNotEmpty()) Log.e(TAG, "Couldn't force-stop $pkg: $out") else Log.i(TAG, "Force-stopped $pkg")
    }

    override fun inputBlocked(): Boolean = injectionBlocked()

    override fun listening(port: Int): Boolean {
        val local = ":%04X".format(port)
        return listOf("/proc/net/tcp", "/proc/net/tcp6").any { path ->
            try {
                File(path).useLines { lines ->
                    lines.drop(1).any { line ->
                        val fields = line.trim().split(Regex("\\s+"))
                        fields.size > 3 && fields[1].endsWith(local) && fields[3] == "0A"
                    }
                }
            } catch (e: IOException) {
                false
            }
        }
    }

    override fun globalSetting(name: String): String =
        run("settings", "get", "global", name).trim()

    override fun bluetoothAddress(): String =
        run("settings", "get", "secure", "bluetooth_address").trim()

    override fun adapterAddress(): String? = try {
        shellAdapter()?.address
    } catch (e: RuntimeException) {
        Log.w(TAG, "Couldn't read the adapter's address", e)
        null
    }

    override fun grant(pkg: String, permissions: Array<String>) {
        for (permission in permissions) run("pm", "grant", pkg, permission)
    }

    override fun wifiMac(ssid: String?): String? = try {
        Hidden.service<IWifiManager>("wifi", "android.net.wifi.IWifiManager").getConnectionInfo(SHELL, null)
            ?.takeIf { ssid == null || it.ssid == "\"$ssid\"" }
            ?.macAddress
    } catch (e: RuntimeException) {
        Log.w(TAG, "Couldn't read the WiFi's address", e)
        null
    }

    /** Parsed from dumpsys wifi, since sysfs is closed to the shell. */
    override fun interfaceMac(iface: String): String? {
        val prefix = "mLinkProperties {InterfaceName: "
        var inInterface: String? = null
        for (raw in run("dumpsys", "wifi").lineSequence()) {
            val line = raw.trim()
            if (line.startsWith(prefix)) {
                inInterface = line.removePrefix(prefix).substringBefore(' ')
            } else if (line.startsWith("mWifiInfo ") && iface == inInterface) {
                val mac = MAC.find(line)?.groupValues?.get(1)
                if (mac != null && mac != "02:00:00:00:00:00") return mac
            }
        }
        return null
    }

    override fun enableBluetooth() {
        run("cmd", "bluetooth_manager", "enable")
        run("cmd", "bluetooth_manager", "wait-for-state:STATE_ON")
    }

    /**
     * Joins the device's AP as the primary network, with network switching locked and autojoin
     * off so it's never joined outside a session.
     */
    override fun joinPrimary(ssid: String, passphrase: String?): String = switchOver(ssid, passphrase).name

    private fun switchOver(ssid: String, passphrase: String?): PrimaryJoin {
        // Apps targeting Q+ can't enable WiFi.
        if ("Wifi is disabled" in run("cmd", "wifi", "status")) {
            Log.i(TAG, "Turning WiFi on")
            run("cmd", "wifi", "set-wifi-enabled", "enabled")
            val on = SystemClock.uptimeMillis() + WIFI_ON_MS
            while ("Wifi is disabled" in run("cmd", "wifi", "status") && SystemClock.uptimeMillis() < on) {
                SystemClock.sleep(PRIMARY_POLL_MS)
            }
        }
        run("cmd", "wifi", "set-network-selection-config", "enabled", "enabled", "-a", "2")
        // Rides out a crowded channel: a missed ARP reply or a weak spell doesn't drop the AP.
        run("cmd", "wifi", "set-ipreach-disconnect", "disabled")
        fun connect() = if (passphrase.isNullOrEmpty()) {
            run("cmd", "wifi", "connect-network", ssid, "open", "-d")
        } else {
            run("cmd", "wifi", "connect-network", ssid, "wpa2", passphrase, "-d")
        }
        val asked = connect()
        if (PrimaryJoin.refused(asked)) {
            // Reports drop lines naming the command, as they may hold the password.
            Log.w(TAG, "Android won't let the shell switch WiFi to $ssid")
            leavePrimary(null)
            return PrimaryJoin.UNAVAILABLE
        }
        if ("Connection failed" in asked) Log.w(TAG, "Android couldn't start connecting to $ssid")
        val connected = "Wifi is connected to \"$ssid\""
        val deadline = SystemClock.uptimeMillis() + PRIMARY_JOIN_MS
        var askedAt = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() < deadline) {
            if (connected in run("cmd", "wifi", "status")) {
                run("cmd", "wifi", "set-connected-score", CONNECTED_SCORE.toString())
                return PrimaryJoin.JOINED
            }
            // A rejected association gets the AP blocklisted; asking again clears that.
            if (SystemClock.uptimeMillis() - askedAt >= PRIMARY_RETRY_MS) {
                Log.i(TAG, "Not on $ssid yet; asking again")
                connect()
                askedAt = SystemClock.uptimeMillis()
            }
            SystemClock.sleep(PRIMARY_POLL_MS)
        }
        Log.w(TAG, "WiFi not switched over to $ssid after ${PRIMARY_JOIN_MS}ms")
        leavePrimary(ssid)
        return PrimaryJoin.TIMED_OUT
    }

    override fun leavePrimary(ssid: String?) {
        if (ssid != null) {
            // list-networks rows: "<id> <ssid> <security>".
            for (line in run("cmd", "wifi", "list-networks").lineSequence()) {
                val cols = line.trim().split(Regex("\\s+"))
                if (cols.size >= 3 && cols[0].all { it.isDigit() } && " $ssid " in line) {
                    run("cmd", "wifi", "forget-network", cols[0])
                }
            }
        }
        run("cmd", "wifi", "set-network-selection-config", "enabled", "enabled", "-a", "0")
        run("cmd", "wifi", "set-ipreach-disconnect", "enabled")
        run("cmd", "wifi", "reset-connected-score")
    }

    // Hidden, need READ_WALLPAPER_INTERNAL. For cropping the original wallpaper to the device's shape.

    override fun wallpaperOriginal(): ParcelFileDescriptor? = try {
        wallpapers().getWallpaperFile(WallpaperManager.FLAG_SYSTEM, false)
    } catch (e: RuntimeException) {
        Log.w(TAG, "No original wallpaper", e)
        null
    }

    override fun wallpaperCrop(width: Int, height: Int): IntArray? = try {
        wallpapers().getBitmapCrops(listOf(Point(width, height)), WallpaperManager.FLAG_SYSTEM, true)
            ?.firstOrNull()?.let { intArrayOf(it.left, it.top, it.right, it.bottom) }
    } catch (e: RuntimeException) {
        Log.w(TAG, "No wallpaper crop for ${width}x$height", e)
        null
    }

    private fun wallpapers() = Hidden.wrap<HiddenWallpaperManager>(WallpaperManager.getInstance(shellContext()))

    @Synchronized
    override fun release() {
        fitting?.cancel(false)
        fitting = null
        appBounds = null
        home = null
        docks = emptyMap()
        launched.clear()
        awake?.stop()
        awake = null
        display?.release()
        display = null
        downAt.clear()
        repeats.values.forEach { it.cancel(false) }
        repeats.clear()
        try {
            closeDevice?.invoke()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't close the VirtualDevice", e)
        }
        closeDevice = null
    }

    override fun destroy() {
        release()
        synchronized(blockLock) { blockHold?.let(::letGo) }
        systemLog?.destroy()
        System.exit(0)
    }
}
