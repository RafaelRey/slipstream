package io.github.cfraz89.slipstream

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.RemoteException
import android.provider.Settings
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** Starts [ShellServer] over wireless debugging, once paired ([Pairing]). */
object ServerStarter {
    private const val TAG = "slipstream"
    private const val PREFS = "adb"
    private const val PAIRED = "paired"
    private const val ADB_WIFI = "adb_wifi_enabled"
    private const val ADVERTISED_MS = 1_500L
    private const val ADVERT_STALE_MS = 5_000L
    /** adbd's classic port, reachable over loopback without a network, until a reboot. */
    const val CLASSIC_PORT = 5555
    private const val CLASSIC_WAIT_TRIES = 25
    private const val CLASSIC_WAIT_MS = 200L
    private const val DISCOVER_MS = 8_000L
    private const val RETRY_MS = 30_000L
    private const val ARRIVE_TRIES = 10
    private const val ARRIVE_MS = 300L
    private const val ADB_SETTLE_MS = 1_500L

    @Volatile private var triedAt = 0L
    @Volatile var lastError: String? = null
        private set

    /** While a start is under way, so the setup list can wait for its outcome. */
    @Volatile var starting = false
        private set

    fun paired(context: Context) = context.getSharedPreferences(PREFS, 0).getBoolean(PAIRED, false)

    fun setPaired(context: Context, paired: Boolean) {
        context.getSharedPreferences(PREFS, 0).edit().putBoolean(PAIRED, paired).apply()
    }

    /**
     * USB debugging keeps adbd, and the server in its process group, running off Wi-Fi. Returns
     * false where it can't be written.
     */
    fun keepAdb(context: Context): Boolean {
        if (!canWriteSettings(context)) return false
        return try {
            Settings.Global.putInt(context.contentResolver, Settings.Global.ADB_ENABLED, 1)
            // A trusted key otherwise lapses after a week without connecting.
            Settings.Global.putLong(context.contentResolver, "adb_allowed_connection_time", 0L)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Couldn't keep USB debugging on", e)
            false
        }
    }

    /** Null where it can't be told: Android 17 hides it from apps, so it's asked of the server. */
    fun usbDebuggingOff(context: Context): Boolean? = if (Build.VERSION.SDK_INT < 37) {
        Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 0
    } else {
        Shell.globalSetting(Settings.Global.ADB_ENABLED)?.trim()?.toIntOrNull()?.let { it == 0 }
    }

    private fun listening(port: Int) = try {
        Socket().use { it.connect(InetSocketAddress(ShellServer.LOOPBACK, port), 500) }
        true
    } catch (e: IOException) {
        false
    }

    /**
     * Android 17 hides the setting from apps, so there it's whether the phone advertises it: [fresh]
     * looks, blocking briefly; otherwise the last look answers and a new one starts when it's stale.
     */
    fun wirelessDebugging(context: Context, fresh: Boolean = true): Boolean {
        if (Settings.Global.getInt(context.contentResolver, ADB_WIFI, 0) != 0) return true
        if (Build.VERSION.SDK_INT < 37) return false
        if (fresh) return advertises(context)
        val last = advert
        if ((last == null || System.currentTimeMillis() - last.at > ADVERT_STALE_MS) && probing.compareAndSet(false, true)) {
            val app = context.applicationContext
            Thread({ try { advertises(app) } finally { probing.set(false) } }, "slipstream-adb-advert").start()
        }
        return last?.on == true
    }

    private class Advert(val on: Boolean, val at: Long)

    @Volatile private var advert: Advert? = null
    private val probing = java.util.concurrent.atomic.AtomicBoolean()

    private fun advertises(context: Context): Boolean {
        val on = Adb.discover(context, Adb.CONNECT, ADVERTISED_MS) != null
        advert = Advert(on, System.currentTimeMillis())
        return on
    }

    /** Granted by the shell server once it has run. */
    fun canWriteSettings(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Developer options and wireless debugging, where [canWriteSettings]. */
    fun enableDebugging(context: Context): Boolean = try {
        Settings.Global.putInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
        Settings.Global.putInt(context.contentResolver, ADB_WIFI, 1)
        true
    } catch (e: SecurityException) {
        false
    }

    /** Starts it in the background where it's down, at most every [RETRY_MS]. */
    fun ensure(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (!paired(app) || now - triedAt < RETRY_MS || Server.current() != null) return
        triedAt = now
        starting = true
        Thread({ start(app) }, "slipstream-server-start").start()
    }

    /** Blocks for up to several seconds. */
    @Synchronized
    fun start(context: Context): Boolean {
        starting = true
        try {
            return startNow(context)
        } finally {
            starting = false
        }
    }

    private fun startNow(context: Context, again: Boolean = true): Boolean {
        if (Server.get() != null) return true
        if (!paired(context)) return false
        keepAdb(context)
        val command = ShellServer.command(context.applicationInfo.sourceDir, Server.token(context))
        // The classic port may not know the key, where it was paired only for wireless debugging.
        val viaClassic = listening(CLASSIC_PORT) && try {
            Adb.shell(Adb.key(context), CLASSIC_PORT, command)
            true
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't start the server over adb's classic port: ${e.message}")
            false
        }
        if (!viaClassic) {
            var port = wirelessPort(context) ?: return false
            // So restarts need no network until the next reboot.
            val classic = openClassicPort(context, port) ?: return false
            port = if (classic) CLASSIC_PORT else wirelessPort(context) ?: return false
            try {
                Adb.shell(Adb.key(context), port, command)
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't start the server: ${e.message}")
                lastError = e.message
                if (e.message?.contains("not paired") == true && port != CLASSIC_PORT) setPaired(context, false)
                return false
            }
        }
        repeat(ARRIVE_TRIES) {
            Server.get()?.let { service ->
                lastError = null
                keepWirelessDebugging(context, service)
                // A first start had no grant to write it with above. Turning it on can restart adbd, and the server with it.
                if (usbDebuggingOff(context) == true && keepAdb(context)) {
                    Thread.sleep(ADB_SETTLE_MS)
                    if (Server.get() == null && again) return startNow(context, false)
                }
                return true
            }
            Thread.sleep(ARRIVE_MS)
        }
        lastError = "The server didn't start"
        return false
    }

    private fun wirelessPort(context: Context): Int? {
        // Wireless debugging goes off with each restart; once granted, it's put back. Its setting can
        // read on while Developer options is off, so both are written regardless.
        if (!enableDebugging(context) && !wirelessDebugging(context)) {
            lastError = "Wireless debugging is off"
            return null
        }
        return Adb.discover(context, Adb.CONNECT, DISCOVER_MS) ?: run {
            lastError = "Wireless debugging isn't reachable: is the phone on Wi-Fi?"
            null
        }
    }

    /** Before the server starts, as adbd restarting takes the server with it. Null where wireless debugging no longer knows the key. */
    private fun openClassicPort(context: Context, port: Int): Boolean? {
        Adb.tcpip(Adb.key(context), port, CLASSIC_PORT)?.let { error ->
            Log.w(TAG, "Couldn't open adb's classic port: $error")
            if (error.contains("not paired")) {
                lastError = "not paired"
                setPaired(context, false)
                return null
            }
        }
        repeat(CLASSIC_WAIT_TRIES) {
            if (listening(CLASSIC_PORT)) {
                Log.i(TAG, "adb's classic port is open")
                return true
            }
            Thread.sleep(CLASSIC_WAIT_MS)
        }
        Log.w(TAG, "adb's classic port didn't open")
        return false
    }

    /** So wireless debugging can be turned back on after a restart without the user. */
    private fun keepWirelessDebugging(context: Context, service: IDisplayService) {
        if (canWriteSettings(context)) return
        try {
            service.grant(context.packageName, arrayOf(Manifest.permission.WRITE_SECURE_SETTINGS))
        } catch (e: RemoteException) {
            Log.w(TAG, "Couldn't grant WRITE_SECURE_SETTINGS", e)
        }
    }
}
