package io.github.cfraz89.slipstream

import android.app.WallpaperManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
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

        /** In Downloads so users can send it without adb. */
        const val SYSTEM_LOG = "/sdcard/Download/slipstream-system.log"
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

        const val PRIMARY_JOIN_MS = 20_000L
        const val PRIMARY_POLL_MS = 500L
        const val WIFI_ON_MS = 5_000L
        const val ASSISTANT_WAIT_MS = 3_000L
        const val DEVICE_DROP_MS = 10_000L
        /** Lets the unit reconnect first, as it would on its own. */
        const val DEVICE_SETTLE_MS = 2_000L
        val MAC = Regex("MAC: ([0-9a-fA-F:]{17})")

        /** The IME defaults to the phone's display. Needs INTERNAL_SYSTEM_WINDOW and a trusted display. */
        fun keyboardHere(displayId: Int) {
            try {
                val binder = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String::class.java).invoke(null, "window") as IBinder
                val windows = Class.forName("android.view.IWindowManager\$Stub")
                    .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                windows.javaClass
                    .getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                    .invoke(windows, displayId, 0 /* DISPLAY_IME_POLICY_LOCAL */)
            } catch (e: ReflectiveOperationException) {
                Log.w(TAG, "The keyboard stays on the phone", e)
            } catch (e: RuntimeException) {
                Log.w(TAG, "The keyboard stays on the phone", e)
            }
        }

        private val setDisplayId by lazy {
            InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
        }

        /** InputManagerGlobal from Android 14; InputManager before. */
        private val injector: Pair<Any, Method> by lazy {
            val manager = try {
                Class.forName("android.hardware.input.InputManagerGlobal")
            } catch (e: ClassNotFoundException) {
                InputManager::class.java
            }
            val instance = manager.getMethod("getInstance").invoke(null)!!
            instance to manager.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }

        @Volatile var injectionRefused = false
            private set

        fun inject(event: InputEvent, displayId: Int) {
            setDisplayId.invoke(event, displayId)
            val (instance, injectInputEvent) = injector
            try {
                injectInputEvent.invoke(instance, event, 0 /* INJECT_INPUT_EVENT_MODE_ASYNC */)
            } catch (e: InvocationTargetException) {
                if (e.cause is SecurityException) injectionRefused = true
                throw e
            }
        }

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

    init {
        startSystemLog()
    }

    private val displayId get() = display?.display?.displayId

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

    /** System logs the app can't read itself. Four 8 MB files. */
    private fun startSystemLog() {
        // A previous service's logcat outlives it; two writers would rotate over each other.
        run("pkill", "-f", SYSTEM_LOG)
        try {
            val command = listOf(
                "logcat", "-b", "main,system,crash", "-v", "time", "-T", "1",
                "-f", SYSTEM_LOG, "-r", "8192", "-n", "3", "*:W",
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
            val created = device?.display ?: DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
                .newInstance(shellContext())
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
        } catch (e: ReflectiveOperationException) {
            Log.e(TAG, "Could not create a display", e)
            -1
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
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "Could not inject a touch", e)
        } finally {
            event.recycle()
        }
    }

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
    } catch (e: ReflectiveOperationException) {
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

    private fun start(component: String, vararg extras: String) {
        val id = displayId ?: return
        var target = component
        if ("/" !in target) {
            // A bare package: resolve-activity prints its launcher activity last.
            val resolved = run(
                "cmd", "package", "resolve-activity", "--brief", "-c",
                "android.intent.category.LAUNCHER", target,
            ).trim()
            target = resolved.substringAfterLast('\n')
            if ("/" !in target) {
                Log.w(TAG, "No launcher activity in $resolved")
                return
            }
        }
        // An existing task on the phone would take the launch there.
        ComponentName.unflattenFromString(target)?.let { moveOver(it.packageName, id) }
        val out = run("am", "start", "--display", id.toString(), "-n", target, *extras)
        if ("Error" in out || "Warning" in out) Log.w(TAG, "Launching $target: ${out.trim()}")
    }

    /** Moves [app]'s full-screen tasks from the phone to the display. */
    private fun moveOver(app: String, id: Int) {
        // Slipstream's own screens belong on the phone.
        if (app == Variant.APP_ID) return
        try {
            val atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
            val tasks = atm.javaClass
                .getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType)
                .invoke(atm, 0 /* DEFAULT_DISPLAY */) as List<*>
            for (task in tasks.filterNotNull()) {
                val base = (task.javaClass.getField("baseActivity").get(task) as? ComponentName)?.packageName
                val mode = task.javaClass.getMethod("getWindowingMode").invoke(task) as Int
                val type = task.javaClass.getField("topActivityType").getInt(task)
                // WINDOWING_MODE_UNDEFINED or FULLSCREEN; ACTIVITY_TYPE_STANDARD.
                if (base != app || mode > 1 || type != 1) continue
                atm.javaClass
                    .getMethod("moveRootTaskToDisplay", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                    .invoke(atm, task.javaClass.getField("taskId").getInt(task), id)
                Log.i(TAG, "Moved $app over from the phone")
            }
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "Couldn't move $app over", e)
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
        val atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
        val top = (atm.javaClass
            .getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType)
            .invoke(atm, 0 /* DEFAULT_DISPLAY */) as List<*>).firstOrNull()
        val owner = top?.let { (it.javaClass.getField("topActivity").get(it) as? ComponentName)?.packageName }
        if (owner == app) {
            atm.javaClass
                .getMethod("moveRootTaskToDisplay", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(atm, top.javaClass.getField("taskId").getInt(top), id)
            Log.i(TAG, "Moved the assistant over from the phone")
            true
        } else {
            false
        }
    } catch (e: ReflectiveOperationException) {
        Log.w(TAG, "Couldn't move the assistant over", e)
        true
    } catch (e: RuntimeException) {
        Log.w(TAG, "Couldn't move the assistant over", e)
        true
    }

    override fun topPackage(): String? {
        val id = displayId ?: return null
        return try {
            val atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
            val tasks = atm.javaClass
                .getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType)
                .invoke(atm, id) as List<*>
            val visible = tasks.filterNotNull().filter {
                try {
                    it.javaClass.getField("isVisible").getBoolean(it)
                } catch (e: NoSuchFieldException) {
                    true
                }
            }
            visible.firstNotNullOfOrNull {
                (it.javaClass.getField("topActivity").get(it) as? ComponentName)?.packageName
            }
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "No top app for display $id", e)
            null
        } catch (e: RuntimeException) {
            Log.w(TAG, "No top app for display $id", e)
            null
        }
    }

    /** Moves the phone's top task over if it's a standard full-screen app. */
    @Synchronized
    override fun bringFromPhone(exclude: String): Boolean {
        val id = displayId ?: return false
        return try {
            val atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
            val tasks = atm.javaClass
                .getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType)
                .invoke(atm, 0 /* DEFAULT_DISPLAY */) as List<*>
            val top = tasks.firstOrNull() ?: return false
            val app = (top.javaClass.getField("topActivity").get(top) as? ComponentName)?.packageName
            val type = top.javaClass.getField("topActivityType").getInt(top)
            val mode = top.javaClass.getMethod("getWindowingMode").invoke(top) as Int
            // ACTIVITY_TYPE_STANDARD; WINDOWING_MODE_UNDEFINED or FULLSCREEN.
            if (app == null || app == exclude || type != 1 || mode > 1) return false
            val task = top.javaClass.getField("taskId").getInt(top)
            atm.javaClass
                .getMethod("moveRootTaskToDisplay", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(atm, task, id)
            Log.i(TAG, "Moved $app over from the phone")
            true
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "Couldn't move the phone's app over", e)
            false
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't move the phone's app over", e)
            false
        }
    }

    /** Moves the app's tasks over first, or the launch would resume it on the phone. */
    @Synchronized
    override fun bringOver(component: String) {
        val id = displayId ?: return
        val app = ComponentName.unflattenFromString(component)?.packageName ?: return
        moveOver(app, id)
        // NEW_TASK | RESET_TASK_IF_NEEDED, as a launcher does; fullscreen also exits PiP.
        run(
            "am", "start", "--display", id.toString(), "--windowingMode", "1", "-f", "0x10200000",
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-n", component,
        )
    }

    /** Drops [address]'s link and reconnects it, which restarts the unit's iAP offers. Blocks. */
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
        val device = adapter.getRemoteDevice(address)
        fun call(name: String) = BluetoothDevice::class.java.getMethod(name).invoke(device)
        try {
            if (call("disconnect") != BluetoothStatusCodes.SUCCESS) return fail("disconnect refused")
            val dropped = SystemClock.uptimeMillis() + DEVICE_DROP_MS
            while (call("isConnected") == true) {
                if (SystemClock.uptimeMillis() > dropped) return fail("link didn't drop")
                Thread.sleep(PRIMARY_POLL_MS)
            }
            Log.i(TAG, "Dropped $address's link")
            Thread.sleep(DEVICE_SETTLE_MS)
            if (call("isConnected") == true) {
                Log.i(TAG, "$address reconnected itself")
            } else if (call("connect") != BluetoothStatusCodes.SUCCESS) {
                return fail("connect refused")
            }
            return true
        } catch (e: ReflectiveOperationException) {
            return fail("hidden call failed", e)
        } catch (e: RuntimeException) {
            return fail("refused", e)
        } catch (e: InterruptedException) {
            return false
        }
    }

    /** Bluetooth's service lookup is only set up in app processes. */
    private val mainlineModules by lazy {
        try {
            Class.forName("android.app.ActivityThread").getMethod("initializeMainlineModules").invoke(null)
        } catch (e: ReflectiveOperationException) {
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
        return (BluetoothManager::class.java.getDeclaredConstructor(Context::class.java).newInstance(ctx)).adapter
    }

    override fun setAppOp(pkg: String, op: String, allowed: Boolean): Boolean {
        val mode = if (allowed) "allow" else "ignore"
        // Runtime permissions' ops are checked by uid.
        val out = run("appops", "set", "--user", "current", "--uid", pkg, op, mode).trim()
        if (out.isNotEmpty()) {
            Log.e(TAG, "Couldn't set $pkg's $op to $mode: $out")
            return false
        }
        Log.i(TAG, "Set $pkg's $op to $mode")
        return true
    }

    /** HyperOS and MIUI refuse it until Developer options' "USB debugging (Security settings)" is on. */
    override fun inputBlocked(): Boolean = injectionRefused ||
        Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) &&
        run("getprop", "persist.security.adbinput").trim() != "1"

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

    override fun grant(pkg: String, permissions: Array<String>) {
        for (permission in permissions) run("pm", "grant", pkg, permission)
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
     * Joins the head unit's AP as the primary network, with network switching locked and autojoin
     * off so it's never joined outside a session.
     */
    override fun joinPrimary(ssid: String, passphrase: String?): Boolean {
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
        if (passphrase.isNullOrEmpty()) {
            run("cmd", "wifi", "connect-network", ssid, "open", "-d")
        } else {
            run("cmd", "wifi", "connect-network", ssid, "wpa2", passphrase, "-d")
        }
        val connected = "Wifi is connected to \"$ssid\""
        val deadline = SystemClock.uptimeMillis() + PRIMARY_JOIN_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (connected in run("cmd", "wifi", "status")) return true
            SystemClock.sleep(PRIMARY_POLL_MS)
        }
        Log.w(TAG, "WiFi not switched over to $ssid after ${PRIMARY_JOIN_MS}ms")
        leavePrimary(ssid)
        return false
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
    }

    // Hidden, need READ_WALLPAPER_INTERNAL. For cropping the original wallpaper to the head unit's shape.

    override fun wallpaperOriginal(): ParcelFileDescriptor? = try {
        WallpaperManager::class.java
            .getMethod("getWallpaperFile", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            .invoke(wallpapers(), WallpaperManager.FLAG_SYSTEM, false) as ParcelFileDescriptor?
    } catch (e: ReflectiveOperationException) {
        Log.w(TAG, "No original wallpaper", e)
        null
    } catch (e: RuntimeException) {
        Log.w(TAG, "No original wallpaper", e)
        null
    }

    override fun wallpaperCrop(width: Int, height: Int): IntArray? = try {
        @Suppress("UNCHECKED_CAST")
        val crops = WallpaperManager::class.java
            .getMethod(
                "getBitmapCrops", List::class.java, Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            )
            .invoke(wallpapers(), listOf(Point(width, height)), WallpaperManager.FLAG_SYSTEM, true)
            as List<Rect>?
        crops?.firstOrNull()?.let { intArrayOf(it.left, it.top, it.right, it.bottom) }
    } catch (e: ReflectiveOperationException) {
        Log.w(TAG, "No wallpaper crop for ${width}x$height", e)
        null
    } catch (e: RuntimeException) {
        Log.w(TAG, "No wallpaper crop for ${width}x$height", e)
        null
    }

    private fun wallpapers() = WallpaperManager.getInstance(shellContext())

    @Synchronized
    override fun release() {
        awake?.stop()
        awake = null
        display?.release()
        display = null
        downAt.clear()
        repeats.values.forEach { it.cancel(false) }
        repeats.clear()
        try {
            closeDevice?.invoke()
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "Couldn't close the VirtualDevice", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't close the VirtualDevice", e)
        }
        closeDevice = null
    }

    override fun destroy() {
        release()
        systemLog?.destroy()
        System.exit(0)
    }
}
