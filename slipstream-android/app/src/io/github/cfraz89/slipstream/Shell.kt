package io.github.cfraz89.slipstream

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import android.view.Surface
import java.io.IOException

/** Client for [DisplayService], served as shell by [ShellServer]. */
object Shell {
    private const val TAG = "slipstream"
    private val MAC = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")

    /** Set while a display is up. */
    @Volatile var active: IDisplayService? = null

    @Volatile var displayId: Int? = null
        private set

    /**
     * Blocks. Relative to the display: [apps], null for all of it; [home] ("pkg/class") fills it;
     * each of [docked] (packages) sits in its [docks] rect while home is up.
     * Apps hiding the system bars fill [immersive], or [apps] without it.
     */
    fun setBounds(
        apps: Rect?,
        home: String = "",
        docks: List<Rect> = emptyList(),
        docked: List<String> = emptyList(),
        immersive: Rect? = null,
    ) {
        fun Rect.ints() = intArrayOf(left, top, right, bottom)
        try {
            active?.setBounds(
                apps?.ints() ?: IntArray(0), home, docks.flatMap { it.ints().asList() }.toIntArray(), docked.toTypedArray(),
                immersive?.ints() ?: IntArray(0),
            )
        } catch (ignored: RemoteException) {
        }
    }

    fun immersiveApps(): Set<String> = try {
        active?.immersiveApps()?.toSet().orEmpty()
    } catch (e: RemoteException) {
        emptySet()
    }

    /** The server's part of a stream's log line; null without a display. */
    fun workload(): String? = try {
        active?.workload()
    } catch (e: RemoteException) {
        null
    }

    /** Waits a few seconds for the server where it's unknown, except on the main thread. */
    fun available(): Boolean =
        (if (Looper.myLooper() == Looper.getMainLooper()) Server.current() else Server.get()) != null

    /** User-facing; null when available. */
    fun problem(): String? = if (available()) null else "Slipstream's service isn't running"

    /** [fallback] if the server is down or the call fails. */
    private inline fun <T> withService(fallback: T, call: (IDisplayService) -> T): T {
        val s = (if (available()) bind() else null) ?: return fallback
        return try {
            call(s)
        } catch (e: RemoteException) {
            fallback
        }
    }

    /**
     * Resumes the kept display, else creates one showing [home]. Returns what detaches it; null
     * without the server.
     */
    fun open(target: Surface, width: Int, height: Int, density: Int, home: String): Runnable? {
        val s = bind() ?: return null
        return try {
            var id = s.resume(target, width, height, density)
            if (id >= 0) {
                Log.i(TAG, "Display back as the last session left it")
            } else {
                id = s.create(target, width, height, density)
                if (id < 0) return null
                s.launch(home)
                Log.i(TAG, "Display up")
            }
            displayId = id
            active = s
            Runnable {
                active = null
                displayId = null
                try {
                    s.detach()
                } catch (ignored: RemoteException) {
                }
            }
        } catch (e: RemoteException) {
            Log.w(TAG, "Display service failed", e)
            null
        }
    }

    /** A throwaway display; [app] is asked to exit on back. Null without the server. */
    fun openPreview(target: Surface, width: Int, height: Int, density: Int, app: String): Runnable? {
        val s = bind() ?: return null
        return try {
            val id = s.create(target, width, height, density)
            if (id < 0) return null
            s.launchExitingOnBack(app)
            displayId = id
            active = s
            Runnable {
                active = null
                displayId = null
                try {
                    s.release()
                } catch (ignored: RemoteException) {
                }
            }
        } catch (e: RemoteException) {
            Log.w(TAG, "Display service failed", e)
            null
        }
    }

    fun topPackage(): String? = try {
        active?.topPackage()
    } catch (e: RemoteException) {
        null
    }

    fun coversHome(): Boolean = try {
        active?.coversHome() == true
    } catch (e: RemoteException) {
        false
    }

    fun keysTo(app: String?) {
        try {
            active?.keysTo(app)
        } catch (ignored: RemoteException) {
        }
    }


    fun launch(component: String) {
        try {
            active?.launch(component)
        } catch (ignored: RemoteException) {
        }
    }

    /** Blocks. */
    fun recentApps(): List<String> = try {
        active?.recentApps()?.toList().orEmpty()
    } catch (e: RemoteException) {
        emptyList()
    }

    /** False without a display. */
    fun bringOver(component: ComponentName): Boolean {
        val s = active ?: return false
        Thread {
            try {
                s.bringOver(component.flattenToString())
            } catch (ignored: RemoteException) {
            }
        }.start()
        return true
    }

    /** Replaces [pkg] with [apk] silently and reopens it; false without the server. Blocks. */
    fun install(apk: java.io.File, pkg: String): Boolean {
        val s = bind() ?: return false
        return try {
            ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY).use {
                s.install(it, "$pkg/${PhoneRemoteActivity::class.java.name}")
            }
        } catch (e: RemoteException) {
            Log.w(TAG, "Couldn't install", e)
            false
        } finally {
            apk.delete()
        }
    }

    /** Blocks while the server is asked for. */
    fun launchOnPhone(component: String) {
        withService(Unit) { it.launchOnPhone(component) }
    }

    /** Without Android's prompt. Blocks. */
    fun enableBluetooth() {
        withService(Unit) { it.enableBluetooth() }
    }

    /** Blocks up to ~15 s. */
    fun reconnectDevice(address: String): Boolean = withService(false) {
        try {
            it.reconnectDevice(address)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't reconnect $address", e)
            false
        }
    }

    fun interfaceMac(iface: String): String? =
        withService(null) { s -> s.interfaceMac(iface)?.takeIf { MAC.matches(it) } }

    /** Null too where the primary WiFi isn't [ssid], if given. */
    fun wifiMac(ssid: String?): String? = withService(null) { it.wifiMac(ssid) }

    /** Blocks up to ~30 s. */
    fun joinPrimary(ssid: String, passphrase: String?): PrimaryJoin =
        withService(PrimaryJoin.UNAVAILABLE) { PrimaryJoin.valueOf(it.joinPrimary(ssid, passphrase)) }

    fun leavePrimary(ssid: String?) {
        withService(Unit) { it.leavePrimary(ssid) }
    }

    /** Cropped as the system would for this size. Null for live wallpapers or without the server. Blocks. */
    fun framedWallpaper(width: Int, height: Int): Bitmap? {
        val s = (if (available()) bind() else null) ?: return null
        return try {
            s.wallpaperOriginal()?.use { original ->
                val decoder = BitmapRegionDecoder.newInstance(original)
                val c = s.wallpaperCrop(width, height)
                val crop = if (c != null && c.size == 4) {
                    Rect(c[0], c[1], c[2], c[3])
                } else {
                    Rect(0, 0, decoder.width, decoder.height)
                }
                crop.intersect(0, 0, decoder.width, decoder.height)
                val options = BitmapFactory.Options().apply { inSampleSize = 1 }
                while (crop.width() / (options.inSampleSize * 2) >= width &&
                    crop.height() / (options.inSampleSize * 2) >= height
                ) {
                    options.inSampleSize *= 2
                }
                Log.i(
                    TAG,
                    "Wallpaper for ${width}x$height: $crop of ${decoder.width}x${decoder.height}",
                )
                val bitmap = decoder.decodeRegion(crop, options)
                decoder.recycle()
                bitmap
            }
        } catch (e: RemoteException) {
            Log.w(TAG, "No framed wallpaper", e)
            null
        } catch (e: IOException) {
            Log.w(TAG, "No framed wallpaper", e)
            null
        } catch (e: RuntimeException) {
            Log.w(TAG, "No framed wallpaper", e)
            null
        }
    }

    fun systemLog(part: Int): ParcelFileDescriptor? = withService(null) { it.systemLog(part) }

    /** Null from a server older than the app, which lacks it. */
    fun globalSetting(name: String): String? = withService(null) { s ->
        try {
            s.globalSetting(name)
        } catch (e: RuntimeException) {
            null
        }
    }

    fun inputBlocked(): Boolean = withService(false) { s ->
        try {
            s.inputBlocked()
        } catch (e: RuntimeException) {
            false
        }
    }

    /** The phone's audio output. Null without the server, or where it can't capture. Blocks. */
    fun captureAudio(sampleRate: Int, channels: Int): ParcelFileDescriptor? = withService(null) { s ->
        try {
            s.captureAudio(sampleRate, channels)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't capture audio", e)
            null
        }
    }

    fun setAppOp(pkg: String, op: String, allowed: Boolean): Boolean = withService(false) { s ->
        try {
            s.setAppOp(pkg, op, allowed)
        } catch (e: RuntimeException) {
            false
        }
    }

    /** The way Android allows; null without the server. */
    fun androidAutoBlock(): AndroidAutoBlock? = withService(null) { s ->
        try {
            AndroidAutoBlock.named(s.androidAutoBlock())
        } catch (e: RuntimeException) {
            null
        }
    }

    /** Null where the server went away, maybe having done it. */
    fun blockAndroidAuto(how: AndroidAutoBlock, holder: IBinder): Boolean? = withService(null) { s ->
        try {
            s.blockAndroidAuto(how.name, holder)
        } catch (e: RuntimeException) {
            false
        }
    }

    fun unblockAndroidAuto(how: AndroidAutoBlock): Boolean = withService(false) { s ->
        try {
            s.unblockAndroidAuto(how.name)
        } catch (e: RuntimeException) {
            false
        }
    }

    fun setSystemLog(on: Boolean, fileKb: Int) = withService(Unit) { s ->
        try {
            s.setSystemLog(on, fileKb)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't set the system log", e)
        }
    }

    fun clearSystemLog() = withService(Unit) { s ->
        try {
            s.clearSystemLog()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't clear the system log", e)
        }
    }

    /** Zero without the server. */
    fun systemLogSize(): Long = withService(0L) { s ->
        try {
            s.systemLogSize()
        } catch (e: RuntimeException) {
            0L
        }
    }

    /** False without the server. */
    fun forceStop(pkg: String): Boolean = withService(false) { s ->
        try {
            s.forceStop(pkg)
            true
        } catch (e: RuntimeException) {
            false
        }
    }

    /** Null without the server. */
    fun listening(port: Int): Boolean? = withService(null) { s ->
        try {
            s.listening(port)
        } catch (e: RuntimeException) {
            null
        }
    }

    fun bluetoothAddress(): String? = withService(null) { it.bluetoothAddress() }

    fun adapterAddress(): String? = withService(null) { it.adapterAddress() }

    /** Grants permissions without prompting. Blocks. */
    fun setUp(pkg: String, permissions: Array<String>, notificationListener: String?) {
        val s = (if (available()) bind() else null) ?: return
        try {
            s.grant(pkg, permissions)
            if (notificationListener != null) s.allowNotificationListener(notificationListener)
        } catch (e: RemoteException) {
            Log.w(TAG, "Couldn't set Slipstream up", e)
        }
    }

    private fun bind(): IDisplayService? = Server.get()

    /** Drops the display kept for the next session. */
    fun unbind() {
        active = null
        try {
            Server.current()?.release()
        } catch (ignored: RemoteException) {
        }
    }
}
