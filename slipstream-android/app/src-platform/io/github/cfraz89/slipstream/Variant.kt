package io.github.cfraz89.slipstream

import android.Manifest
import android.app.ActivityTaskManager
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
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.os.SystemProperties
import android.os.UserHandle
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Surface
import android.view.WindowManagerGlobal
import java.time.Duration

/** The platform build: preinstalled and platform-signed on a headless board, so it never prompts. */
object Variant {
    private const val TAG = "slipstream"

    /** Self-granted. */
    private val RUNTIME_PERMISSIONS = arrayOf(
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_ADVERTISE,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.NEARBY_WIFI_DEVICES,
        Manifest.permission.POST_NOTIFICATIONS,
        Manifest.permission.READ_PHONE_STATE,
    )

    fun prepare(context: Context) {
        val pm = context.packageManager
        for (permission in RUNTIME_PERMISSIONS) {
            if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                try {
                    pm.grantRuntimePermission(
                        context.packageName, permission,
                        UserHandle.getUserHandleForUid(Process.myUid()),
                    )
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Could not grant $permission", e)
                }
            }
        }
    }

    /** No resources of its own. */
    val NOTIFICATION_ICON = android.R.drawable.stat_sys_data_bluetooth

    val REPORTER: Native.Reporter? = null

    fun reportContext(name: String, values: Map<String, Any?>) {}

    /** No previews. */
    fun sessionStill(context: Context, id: String, panel: Pair<Int, Int>, still: android.graphics.Bitmap) {}

    /** Media audio isn't captured on the platform build yet. */
    fun captureAudio(sampleRate: Int, channels: Int): android.os.ParcelFileDescriptor? = null

    fun foregroundServiceTypes() = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE

    fun onStartCommand(service: Service, intent: Intent?) = Service.START_STICKY

    /** Read from sysfs directly. */
    fun interfaceMac(iface: String): String? = null

    /** Uses the STA+STA local-only join. */
    fun joinPrimary(ssid: String, passphrase: String?): Boolean? = null

    fun nativeAndroidAuto(context: Context): Boolean = false

    fun leavePrimary(ssid: String?) {}

    fun accessoryWifiJoined(context: Context) {}

    fun onStatus(context: Context, text: String, retryable: Boolean) {}

    fun onFailure(context: Context, message: String) {}

    fun onLinked(context: Context, linked: Boolean) {}

    /** Stays stopped until the next boot. */
    fun onStopRequested(context: Context) {}

    /** Headless, so any head unit may connect. */
    const val APPROVES_DEVICES = false

    fun onDisconnectRequested(context: Context) {}

    fun deviceWaiting(context: Context, address: String, name: String?) {}

    fun openApp(context: Context): PendingIntent? = PendingIntent.getActivity(
        context, 0, Intent(context, SettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    fun onServiceDestroyed(service: Service) {}

    const val PREFS = "slipstream"

    /** Falls back to the `persist.slipstream.<key>` property, which the product may set. */
    fun setting(context: Context, key: String, fallback: String): String =
        prefs(context).getString(key, null) ?: SystemProperties.get("persist.slipstream.$key", fallback)

    fun prefs(context: Context): SharedPreferences = Profiles.prefs(context)

    val ON_CONNECT = listOf(Previews.HOME)

    fun launcherIcon(context: Context): Drawable? = null

    fun makeDiscoverable(adapter: BluetoothAdapter) {
        // Zero never times out.
        adapter.setDiscoverableTimeout(Duration.ZERO)
        adapter.setScanMode(BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE)
    }

    /** True: handled, no system dialog. */
    fun confirmPairing(device: BluetoothDevice, intent: Intent): Boolean {
        val variant = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1)
        Log.i(TAG, "Pairing request from ${device.address}, variant $variant")
        if (variant == BluetoothDevice.PAIRING_VARIANT_PIN) {
            device.setPin("0000")
        } else {
            device.setPairingConfirmation(true)
        }
        return true
    }

    fun canPage() = true

    /** [Bluetooth] pairs directly here. */
    fun carPlayFound(device: BluetoothDevice) {}

    fun isConnected(device: BluetoothDevice) = device.isConnected

    fun connect(device: BluetoothDevice): Boolean = try {
        device.connect()
        true
    } catch (e: RuntimeException) {
        Log.w(TAG, "Could not page ${device.address}", e)
        false
    }

    fun disconnect(device: BluetoothDevice) {
        try {
            device.disconnect()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not disconnect ${device.address}", e)
        }
    }

    /** Paging makes it unnecessary. */
    fun renewLink(device: BluetoothDevice) = false

    fun carPlayBusy(context: Context, unit: String?) {}

    fun bluetoothAddress(context: Context, adapter: BluetoothAdapter): String? = adapter.address

    fun blocker(context: Context): String? = null

    fun setupIssues(context: Context): Loadable<List<String>> = Loadable.Loaded(emptyList())

    /** A session back within this resumes the screen as it was. */
    private const val KEEP_MS = 5 * 60_000L

    /** elapsedRealtime; 0 for never. */
    private var closedAt = 0L

    /** The default display, resized to the view and mirrored 1:1 into [target]. */
    fun openDisplay(context: Context, width: Int, height: Int, density: Int, target: Surface): Runnable {
        try {
            val wm = WindowManagerGlobal.getWindowManagerService()
            wm?.setForcedDisplaySize(Display.DEFAULT_DISPLAY, width, height)
            wm?.setForcedDisplayDensityForUser(Display.DEFAULT_DISPLAY, density, UserHandle.USER_CURRENT)
        } catch (e: Exception) {
            Log.w(TAG, "Could not resize the display", e)
        }
        val display = context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
            "slipstream", width, height, density, target,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or DisplayManager.VIRTUAL_DISPLAY_FLAG_SECURE,
        )
        if (closedAt == 0L || SystemClock.elapsedRealtime() - closedAt > KEEP_MS) openOnConnect(context)
        return Runnable {
            display.release()
            closedAt = SystemClock.elapsedRealtime()
        }
    }

    /** The home screen, or the chosen app while it's installed. */
    private fun openOnConnect(context: Context) {
        val app = Choices.current(context)
        val intent = if (Choices.isApp(app)) {
            ComponentName.unflattenFromString(app)?.let { Intent(Intent.ACTION_MAIN).setComponent(it) }
                ?: context.packageManager.getLaunchIntentForPackage(app)
        } else {
            null
        }
        if (intent == null) {
            if (Choices.isApp(app)) Log.w(TAG, "$app isn't installed; the head unit gets the home screen")
            goHome(context)
            return
        }
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not open $app", e)
        }
    }

    fun touch(context: Context, viewX: Int, viewY: Int, viewWidth: Int, viewHeight: Int): Touch =
        TouchInjector(viewX, viewY, viewWidth, viewHeight)

    fun switchgear(context: Context, code: Int, down: Boolean) {
        Switchgear.key(context, code, down)
    }

    @Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
    fun homeKey(context: Context, action: Action, down: Boolean) = false

    fun showsAndroid(context: Context) = true

    fun temperature(context: Context): Loadable<String> = Loadable.Failed(UnsupportedOperationException("No weather here"))

    fun remote(context: Context, code: Int, down: Boolean) {
        Switchgear.remote(context, code, down)
    }

    fun topPackage(): String? = try {
        ActivityTaskManager.getService().focusedRootTaskInfo?.topActivity?.packageName
    } catch (e: RemoteException) {
        null
    } catch (e: RuntimeException) {
        Log.w(TAG, "No top app", e)
        null
    }

    /** The head unit mirrors the default display, so Home goes there too. */
    fun key(context: Context, code: Int, down: Boolean) {
        inject(code, down, 0)
    }

    fun inject(code: Int, down: Boolean, meta: Int) {
        val now = SystemClock.uptimeMillis()
        val event = KeyEvent(
            now, now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0, meta,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD,
        )
        try {
            val global = Class.forName("android.hardware.input.InputManagerGlobal")
            val input = global.getMethod("getInstance").invoke(null)
            global.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
                .invoke(input, event, 0 /* INJECT_INPUT_EVENT_MODE_ASYNC */)
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "Could not inject key $code", e)
        }
    }

    fun key(context: Context, code: Int) {
        key(context, code, true)
        key(context, code, false)
    }

    fun goHome(context: Context) {
        key(context, 3 /* KEYCODE_HOME */)
    }

    /** The display mirrors the phone's and its taskbar, so the relay draws the system bar beside it. */
    fun barsInDisplay(context: Context) = false

    fun showBars(context: Context, layout: Navbar.Layout): Runnable? = null

    fun relayBar(
        context: Context, strip: android.graphics.Rect, bar: Navbar.Bar, draw: (android.graphics.Bitmap) -> Unit,
    ): RelayBar? = null

    fun recentApps(): List<String> = emptyList()

    fun pinnedApps(context: Context): List<android.content.ComponentName> = emptyList()

    fun allApps() {}

    fun switchTo(context: Context, app: String) {}
}
