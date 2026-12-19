// Adapted from MoonClicker (MIT, Martin Kuo): engine/.../service/VirtualDevices.kt, and its
// docs/research/vd-display-group-android17.md.
package io.github.cfraz89.slipstream

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Process
import android.util.Log
import android.view.Surface
import io.github.cfraz89.slipstream.hidden.Hidden
import io.github.cfraz89.slipstream.hidden.ICompanionDeviceManager
import io.github.cfraz89.slipstream.hidden.VirtualDeviceManager
import io.github.cfraz89.slipstream.hidden.VirtualDeviceParamsBuilder

/**
 * A VirtualDevice display has its own display and power group, so it stays awake and unlocked
 * with the phone's screen off; on Android 17 other virtual displays sleep and lock with the phone.
 * Needs a companion association, made for a fake MAC with `cmd companiondevice`. Runs as shell.
 */
class VirtualDevices(private val context: Context) {
    /** [close] closes the device and its display. */
    class Created(val display: VirtualDisplay, val close: () -> Unit)

    private companion object {
        const val TAG = "slipstream"
        const val SHELL = "com.android.shell"
        const val PROFILE = "android.app.role.COMPANION_DEVICE_APP_STREAMING"
        /** Locally administered; "73:6c" is "sl". */
        const val MAC = "02:73:6c:00:00:01"
        /** `VirtualDeviceParams.LOCK_STATE_ALWAYS_UNLOCKED`. */
        const val LOCK_STATE_ALWAYS_UNLOCKED = 1
        /** `VirtualDeviceParams.POLICY_TYPE_RECENTS` and `DEVICE_POLICY_CUSTOM`. */
        const val POLICY_TYPE_RECENTS = 2
        const val DEVICE_POLICY_CUSTOM = 1
        /** `UserHandle.PER_USER_RANGE`. */
        const val PER_USER_RANGE = 100000
        const val POLL_ATTEMPTS = 20
        const val POLL_MS = 50L
    }

    private val userId = Process.myUid() / PER_USER_RANGE

    /** Null if unsupported; the caller falls back to a plain virtual display. */
    fun create(name: String, width: Int, height: Int, density: Int, surface: Surface, flags: Int): Created? = try {
        val association = association() ?: associate()
        if (association == null) {
            Log.w(TAG, "No companion association for a VirtualDevice")
            null
        } else {
            createOn(association, name, width, height, density, surface, flags)
        }
    } catch (e: java.io.IOException) {
        Log.w(TAG, "No VirtualDevice display", e)
        null
    } catch (e: RuntimeException) {
        Log.w(TAG, "No VirtualDevice display", e)
        null
    }

    private fun createOn(
        association: Int, name: String, width: Int, height: Int, density: Int, surface: Surface, flags: Int,
    ): Created? {
        val service = Hidden.binder("virtualdevice", "android.companion.virtual.IVirtualDeviceManager")
        val manager = Hidden.new<VirtualDeviceManager>(
            "android.companion.virtual.VirtualDeviceManager", service, ShellContext(context),
        )

        val builder = Hidden.new<VirtualDeviceParamsBuilder>("android.companion.virtual.VirtualDeviceParams\$Builder")
        builder.setLockState(LOCK_STATE_ALWAYS_UNLOCKED)
        // Out of the phone's Recents, where tapping a task would pull it onto the phone.
        builder.setDevicePolicy(POLICY_TYPE_RECENTS, DEVICE_POLICY_CUSTOM)
        val device = manager.createVirtualDevice(association, builder.build())
        val close = { device.close() }

        val config = VirtualDisplayConfig.Builder(name, width, height, density)
            .setSurface(surface)
            .setFlags(flags)
            .build()
        val display = try {
            device.createVirtualDisplay(config, null, null)
        } catch (e: RuntimeException) {
            close()
            throw e
        }
        if (display == null) {
            close()
            return null
        }
        return Created(display, close)
    }

    private fun association(): Int? {
        val cdm = Hidden.service<ICompanionDeviceManager>(
            Context.COMPANION_DEVICE_SERVICE, "android.companion.ICompanionDeviceManager",
        )
        return cdm.getAssociations(SHELL, userId)
            .firstOrNull { it.getDeviceMacAddress()?.toString().equals(MAC, ignoreCase = true) }
            ?.getId()
    }

    /** Polls: the command returns before the association is stored. */
    private fun associate(): Int? {
        val process = ProcessBuilder("cmd", "companiondevice", "associate", userId.toString(), SHELL, MAC, PROFILE, "false")
            .redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().use { it.readText() }.trim()
        process.waitFor()
        Log.i(TAG, "Companion association for the head unit's display: $out")
        repeat(POLL_ATTEMPTS) {
            association()?.let { return it }
            Thread.sleep(POLL_MS)
        }
        return null
    }

    /** Reports the shell's package however the VirtualDevice service asks. */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = SHELL
        override fun getOpPackageName() = SHELL
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(Process.myUid()).setPackageName(SHELL).build()
    }
}
