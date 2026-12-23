package io.github.cfraz89.slipstream

import android.app.ActivityManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.Surface
import io.github.cfraz89.slipstream.aa.AndroidAuto
import io.github.cfraz89.slipstream.launcher.AllAppsActivity
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.ShortcutStore
import io.github.cfraz89.slipstream.launcher.Prefs as LauncherPrefs

/** The generic build: a normal app, using its shell server for what the platform build gets as a system app. */
object Variant {
    private const val TAG = "slipstream"

    const val PREFS = "slipstream"
    val NOTIFICATION_ICON = R.drawable.ic_sl_notify
    const val LOG_FILE = "slipstream.log"
    val REPORTER: Native.Reporter? get() = Reports.CORE

    fun reportContext(name: String, values: Map<String, Any?>) = Reports.context(name, values)

    /** Of the session's display, for [id]'s preview. */
    fun sessionStill(context: Context, id: String, panel: Pair<Int, Int>, still: android.graphics.Bitmap) =
        DisplayStills.live(context, id, panel, still)
    /** Constant for the shell server, which has no app context. */
    const val APP_ID = "io.github.cfraz89.slipstream"

    fun prepare(context: Context) {
        Profiles.global(context).edit().putBoolean("linked", false).apply()
        LogFiles.start(context)
    }

    /** The phone's audio output, from the shell server. Blocks. */
    fun captureAudio(sampleRate: Int, channels: Int) = Shell.captureAudio(sampleRate, channels)

    fun foregroundServiceTypes() = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE

    /** Sticky: it listens until turned off. */
    fun onStartCommand(service: Service, intent: Intent?) = Service.START_STICKY

    fun onStatus(context: Context, text: String, retryable: Boolean) {
        Profiles.global(context).edit().putString("status", text).putBoolean("retryable", retryable).apply()
    }

    /** Something that went wrong, a connection say, for home to show a while. */
    fun onFailure(context: Context, message: String) {
        PhoneRemoteActivity.failure = PhoneRemoteActivity.Companion.Failure(message, SystemClock.uptimeMillis())
    }

    fun onLinked(context: Context, linked: Boolean) {
        Profiles.global(context).edit().putBoolean("linked", linked).apply()
    }

    private const val PHONE_REMOTE = "$APP_ID/$APP_ID.PhoneRemoteActivity"

    fun onStopRequested(context: Context) {
        SlipstreamMode.setListening(context, false)
    }

    /** Each head unit waits for the user to enable it. */
    const val APPROVES_DEVICES = true

    /** Back to the connection screen rather than closing it. */
    fun onDisconnectRequested(context: Context) {
        PhoneRemoteActivity.home()
    }

    /** A disabled head unit wants to connect; [name] null when it's gone or enabled. */
    fun deviceWaiting(context: Context, address: String, name: String?) {
        if (name != null) {
            NearbyUnits.put(NearbyUnit(address, name, NearbyUnit.State.DISABLED))
        } else {
            NearbyUnits.remove(address, NearbyUnit.State.DISABLED)
        }
    }

    fun openApp(context: Context): PendingIntent? = PendingIntent.getActivity(
        context, 0, Intent(context, PhoneRemoteActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    private const val STOP_GRACE_MS = 1500L

    /**
     * Kills the process after teardown, to drop the native session, listeners and network
     * requests, unless one of its screens is showing. The kept display goes after the WiFi is released.
     */
    fun onServiceDestroyed(service: Service) {
        PhoneRemoteActivity.close()
        AccessoryWifi.afterShell {
            Shell.unbind()
            Handler(Looper.getMainLooper()).postDelayed({
                val state = ActivityManager.RunningAppProcessInfo()
                ActivityManager.getMyMemoryState(state)
                if (state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) {
                    return@postDelayed
                }
                LogFiles.stop()
                Process.killProcess(Process.myPid())
            }, STOP_GRACE_MS)
        }
    }

    fun setting(context: Context, key: String, fallback: String): String =
        prefs(context).getString(key, fallback) ?: fallback

    /** The selected profile's settings. */
    fun prefs(context: Context): SharedPreferences = Profiles.prefs(context)

    /** The user does this from settings. */
    fun makeDiscoverable(adapter: BluetoothAdapter) {}

    /** The user confirms in the system dialog. */
    fun confirmPairing(device: BluetoothDevice, intent: Intent): Boolean {
        Log.i(TAG, "Pairing request from ${device.address}; the user confirms it")
        NearbyUnits.put(NearbyUnit(device.address, SlipstreamService.name(device), NearbyUnit.State.PAIRING))
        return false
    }

    /** Apps can't page; Slipstream dials the head unit's iAP service. */
    fun canPage() = false

    fun carPlayFound(device: BluetoothDevice) {
        NearbyUnits.put(NearbyUnit(device.address, SlipstreamService.name(device), NearbyUnit.State.UNPAIRED))
    }

    /** Apps can't see the ACL link; the phone's profiles reconnect a bonded unit. */
    fun isConnected(device: BluetoothDevice) = true

    fun connect(device: BluetoothDevice) = false

    fun disconnect(device: BluetoothDevice) {}

    /** [unit]: connecting to or connected to it over CarPlay; null when neither. */
    fun carPlayBusy(context: Context, unit: String?) = AndroidAutoSwitch.update(context, unit)

    /** Prompts the unit to offer a fresh iAP channel by reconnecting it. */
    fun renewLink(device: BluetoothDevice) = Shell.reconnectDevice(device.address)

    /**
     * Apps get a placeholder address; the CFMOTO checks the real one in CarPlayAvailability. Cached
     * so Android Auto works without the shell server.
     */
    fun bluetoothAddress(context: Context, adapter: BluetoothAdapter): String? {
        rememberBluetoothAddress(context)?.let { return it }
        Log.w(TAG, "No Bluetooth address from the shell server; the head unit gets a placeholder")
        return adapter.address
    }

    /** Blocks. */
    fun rememberBluetoothAddress(context: Context): String? {
        val read = Shell.bluetoothAddress()
        if (read != null) {
            Profiles.global(context).edit().putString("bluetooth_address", read).apply()
            return read
        }
        return Profiles.global(context).getString("bluetooth_address", null)
    }

    fun knowsBluetoothAddress(context: Context) = Profiles.global(context).contains("bluetooth_address")

    fun setupIssues(context: Context): Loadable<List<String>> = SetupIssue.of(context).map { issues -> issues.map { it.text } }

    /**
     * Why a session can't start: Slipstream mode needs the shell server for the display, and the CFMOTO
     * won't answer until the real Bluetooth address has been read once.
     */
    fun blocker(context: Context): String? {
        val problem = Shell.problem() ?: return null
        return when {
            // Paired, it can start over the head unit's WiFi before the display opens.
            SlipstreamMode.isOn(context) -> problem.takeUnless { ServerStarter.paired(context) }
            knowsBluetoothAddress(context) -> null
            else -> "$problem, and Slipstream hasn't read the phone's Bluetooth address yet"
        }
    }

    /** The head unit may check it against its AP's station list. Null without the shell server. */
    fun interfaceMac(iface: String) = Shell.interfaceMac(iface)

    /**
     * Joins the head unit's AP as the primary network, so the radio stays on one channel. Null
     * where it can't, for a local-only request instead. Blocks.
     */
    fun joinPrimary(ssid: String, passphrase: String?): Boolean? =
        if (Shell.available()) Shell.joinPrimary(ssid, passphrase) else null

    /** Android Auto projecting to a head unit natively, through the Car App Library's provider. */
    fun nativeAndroidAuto(context: Context): Boolean {
        if (AndroidAuto.active) return false
        return try {
            context.contentResolver.query(CAR_CONNECTION, arrayOf("CarConnectionState"), null, null, null)?.use {
                it.moveToFirst() && it.getInt(0) == CAR_CONNECTION_PROJECTION
            } == true
        } catch (e: Exception) {
            false
        }
    }

    private val CAR_CONNECTION = Uri.parse("content://androidx.car.app.connection")
    private const val CAR_CONNECTION_PROJECTION = 2

    /**
     * After a reboot away from known Wi-Fi, the head unit's is the first network wireless debugging
     * can start the server over.
     */
    fun accessoryWifiJoined(context: Context) {
        if (Shell.available() || !ServerStarter.paired(context)) return
        val app = context.applicationContext
        Thread({
            Log.i(TAG, "Starting the server over the accessory's WiFi")
            if (!ServerStarter.start(app)) Log.w(TAG, "Couldn't start the server over the accessory's WiFi: ${ServerStarter.lastError}")
        }, "slipstream-server-start").start()
    }

    /** A null SSID only unlocks switching. Blocks. */
    fun leavePrimary(ssid: String?) {
        Shell.leavePrimary(ssid)
    }

    private const val LAUNCHER = "$APP_ID/$APP_ID.launcher.HomeActivity"

    /** The phone's home isn't offered: Pixel Launcher crashes or draws nothing on a second display. */
    val ON_CONNECT = listOf(Choices.LAUNCHER)

    fun launcherIcon(context: Context): Drawable? = context.getDrawable(R.drawable.ic_launcher)

    private fun appFor(context: Context): String {
        homeAppToLayout(context)
        return LAUNCHER
    }

    /** An app chosen for home becomes the launcher's single pane. */
    fun homeAppToLayout(context: Context) {
        val app = Choices.current(context)
        if (!Choices.isApp(app)) return
        LauncherPrefs.setSide(context, 0, app.substringBefore('/'))
        LauncherPrefs.setSplitLayout(context, LauncherPrefs.splitLayout(context).copy(share = 1f))
        Choices.choose(context, Choices.LAUNCHER)
    }

    /** Null without the shell server in Slipstream mode. */
    fun openDisplay(context: Context, width: Int, height: Int, density: Int, target: Surface): Runnable? {
        if (!SlipstreamMode.isOn(context)) {
            val close = AndroidAuto.open(context, width, height, target)
            showRemote(context)
            return Runnable {
                close.run()
                hideRemote()
            }
        }
        // Waits on a start under way from [accessoryWifiJoined].
        if (!Shell.available()) ServerStarter.start(context.applicationContext)
        val close = Shell.open(target, width, height, density, appFor(context), LAUNCHER)
        if (close == null) {
            Log.e(TAG, "No display: the shell server isn't running")
            return null
        }
        showRemote(context)
        return Runnable {
            hideRemote()
            close.run()
        }
    }

    /** Long enough for a mode change to bring the display back. */
    private const val REMOTE_LINGER_MS = 500L

    /** Brings the app's task forward as it was, keeping settings open over the remote. */
    private fun showRemote(context: Context) {
        val reopened = PhoneRemoteActivity.connected
        PhoneRemoteActivity.connected = true
        // The display reopening mid-session, e.g. on a mode or scale change from settings.
        if (reopened && PhoneRemoteActivity.open) return
        if (SystemClock.uptimeMillis() - hiddenAt < REMOTE_LINGER_MS) return
        if (Shell.available()) {
            Shell.launchOnPhone(PHONE_REMOTE)
        } else {
            // Background activity starts may be refused; the notification opens it then.
            try {
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                    context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't open the phone remote", e)
            }
        }
    }

    private var hiddenAt = Long.MIN_VALUE / 2

    private fun hideRemote() {
        hiddenAt = SystemClock.uptimeMillis()
        PhoneRemoteActivity.connected = false
        Handler(Looper.getMainLooper()).postDelayed(
            // The connection screen stays up, keeping the phone awake for the reconnect.
            { if (!PhoneRemoteActivity.connected) PhoneRemoteActivity.home() }, REMOTE_LINGER_MS,
        )
    }

    /** Null without the shell server in Slipstream mode. */
    fun openPreview(context: Context, width: Int, height: Int, density: Int, target: Surface): Runnable? =
        if (SlipstreamMode.isOn(context)) Shell.openPreview(target, width, height, density, appFor(context))
        else AndroidAuto.open(context, width, height, target)

    fun touch(context: Context, viewX: Int, viewY: Int, viewWidth: Int, viewHeight: Int) =
        Touch { action, pointer, panelX, panelY ->
            if (AndroidAuto.active) {
                AndroidAuto.touch(action, pointer, panelX, panelY, viewX, viewY, viewWidth, viewHeight)
                return@Touch
            }
            val display = Shell.active ?: return@Touch
            if (action == Touch.DOWN && pointer == 0) HomeFocus.touched(panelX - viewX, panelY - viewY)
            BarWindow.touched(action, pointer, panelX - viewX, panelY - viewY)
            try {
                display.touch(action, pointer, panelX - viewX, panelY - viewY)
            } catch (e: RemoteException) {
                Log.w(TAG, "Touch lost", e)
            }
        }

    fun topPackage() = Shell.topPackage()

    private const val KEYCODE_HOME = 3

    fun switchgear(context: Context, code: Int, down: Boolean) {
        if (AndroidAuto.active) AndroidAuto.key(context, code, down) else Switchgear.key(context, code, down)
    }

    /** Whether home's d-pad focus took [action]. */
    fun homeKey(context: Context, action: Action, down: Boolean) = HomeFocus.claims(context, action, down)

    /** Whether the system bar is drawn: Slipstream mode. */
    fun showsAndroid(context: Context) = SlipstreamMode.isOn(context)

    /** Blocks. */
    fun temperature(context: Context): Loadable<String> =
        io.github.cfraz89.slipstream.launcher.Weather.now(context).map { "${it.temperature}${it.unit}" }

    fun remote(context: Context, code: Int, down: Boolean) {
        if (AndroidAuto.active) AndroidAuto.remote(code, down) else Switchgear.remote(context, code, down)
    }

    /** Home as a key would go to the phone's home on an undecorated display, so it relaunches instead. */
    fun key(context: Context, code: Int, down: Boolean) {
        when (code) {
            KEYCODE_HOME -> if (down) goHome(context)
            KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST -> if (down) voice()
            else -> inject(code, down, 0)
        }
    }

    fun inject(code: Int, down: Boolean, meta: Int) {
        val display = Shell.active ?: return
        try {
            display.key(code, down, meta)
        } catch (e: RemoteException) {
            Log.w(TAG, "Key $code lost", e)
        }
    }

    private fun voice() {
        val display = Shell.active ?: return
        try {
            display.voice()
        } catch (e: RemoteException) {
            Log.w(TAG, "Voice lost", e)
        }
    }

    fun key(context: Context, code: Int) {
        key(context, code, true)
        key(context, code, false)
    }

    fun opensLauncher(context: Context) = appFor(context) == LAUNCHER

    fun openLauncher() {
        Shell.launch(LAUNCHER)
    }

    /** Freeform windows keep apps clear of strips of the display that the launcher draws the bars in. */
    fun barsInDisplay(context: Context) =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT) ||
            android.provider.Settings.Global.getInt(context.contentResolver, "enable_freeform_support", 0) != 0

    fun relayBar(context: Context, strip: Rect, bar: Navbar.Bar, draw: (Bitmap) -> Unit): RelayBar? =
        PresentedBar(context, strip, bar, draw)

    /** Off the main thread. */
    fun showBars(context: Context, layout: Navbar.Layout): Runnable? {
        if (barsInDisplay(context)) return BarWindow.show(context, layout)
        Shell.setBounds(null)
        return null
    }

    /** Blocks. */
    fun recentApps(): List<String> = Shell.recentApps()

    /** Toggles home's app drawer; without home there, one over whatever's on the display. */
    fun allApps() {
        HomeBars.toggleDrawer?.let { return it() }
        if (!AllAppsActivity.close()) Shell.launch("$APP_ID/${AllAppsActivity::class.java.name}")
    }

    /** The launcher's shortcuts, in slot order. */
    fun pinnedApps(context: Context): List<ComponentName> =
        ShortcutStore.all(context).distinct()

    /** [app] is a package or a component; as a launcher icon does, an open task comes to the front. */
    fun switchTo(context: Context, app: String) {
        val component = ComponentName.unflattenFromString(app)
            ?: context.packageManager.getLaunchIntentForPackage(app)?.component
        component?.let { Shell.bringOver(it) }
    }

    /** Closes home's drawer: a raised home gets no new intent. */
    fun goHome(context: Context) {
        val display = Shell.active ?: return
        if (io.github.cfraz89.slipstream.launcher.HomeBars.drawerOpen) {
            io.github.cfraz89.slipstream.launcher.HomeBars.toggleDrawer?.invoke()
        }
        try {
            display.launch(appFor(context))
        } catch (e: RemoteException) {
            Log.w(TAG, "Home lost", e)
        }
    }
}
